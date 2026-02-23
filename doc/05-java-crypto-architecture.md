# 05 — Java Cryptography Architecture (JCA) Deep Dive

> This document explains how the Java Cryptography Architecture (JCA) works under the hood,
> how our service interfaces with it, and the complete call chain from `cipher.doFinal()`
> down to hardware AES-NI instructions.

---

## Table of Contents

1. [JCA Overview](#1-jca-overview)
2. [Provider Architecture](#2-provider-architecture)
3. [The Cipher Lifecycle](#3-the-cipher-lifecycle)
4. [SecretKeySpec Internals](#4-secretkeyspec-internals)
5. [GCMParameterSpec Internals](#5-gcmparameterspec-internals)
6. [SecureRandom Internals](#6-securerandom-internals)
7. [Hardware Acceleration (AES-NI)](#7-hardware-acceleration-aes-ni)
8. [JCA Class Diagram for Our Service](#8-jca-class-diagram-for-our-service)

---

## 1. JCA Overview

The Java Cryptography Architecture is a framework that provides:

```
┌────────────────────────────────────────────────────────────┐
│                    Application Code                        │
│              (PhotoEncryptionService)                       │
├────────────────────────────────────────────────────────────┤
│                    JCA API Layer                           │
│   Cipher  │  SecretKeySpec  │  GCMParameterSpec            │
│   SecureRandom  │  KeyGenerator  │  Mac                    │
├────────────────────────────────────────────────────────────┤
│                    SPI (Service Provider Interface)        │
│   CipherSpi  │  SecureRandomSpi  │  KeyGeneratorSpi        │
├────────────────────────────────────────────────────────────┤
│                    Providers                               │
│   SunJCE (default)  │  SunPKCS11  │  BouncyCastle         │
├────────────────────────────────────────────────────────────┤
│                    Native / Hardware                       │
│   AES-NI instructions  │  /dev/urandom  │  PKCS#11 HSM     │
└────────────────────────────────────────────────────────────┘
```

### Design Pattern: Strategy via Providers

JCA uses the **provider pattern** (a variant of Strategy). When you call
`Cipher.getInstance("AES/GCM/NoPadding")`, JCA:

1. Searches registered providers in priority order.
2. Finds the first provider that implements `AES/GCM/NoPadding`.
3. Returns a `Cipher` backed by that provider's `CipherSpi` implementation.

The application code (our service) never directly references the provider — it only
uses the abstract JCA API. This allows swapping providers (e.g., SunJCE → BouncyCastle)
without changing application code.

---

## 2. Provider Architecture

### Default Providers (OpenJDK 17+)

```
Priority  Provider Name    Provides (relevant to us)
────────  ───────────────  ──────────────────────────────────
1         SUN              SecureRandom (NativePRNG, SHA1PRNG)
2         SunRsaSign       RSA signatures (not used by us)
3         SunEC            Elliptic Curve (not used by us)
4         SunJSSE          TLS (not used by us)
5         SunJCE           AES, AES/GCM/NoPadding, HmacSHA256, etc.
6         SunPKCS11        (if configured) delegates to native PKCS#11 HSM
```

### What Happens During Cipher.getInstance("AES/GCM/NoPadding")?

```java
// Pseudocode of JCA provider lookup:

Cipher.getInstance("AES/GCM/NoPadding")
  │
  ├─ Parse transformation: algorithm="AES", mode="GCM", padding="NoPadding"
  │
  ├─ for each registered Provider (in priority order):
  │     if provider.hasService("Cipher", "AES/GCM/NoPadding"):
  │       CipherSpi spi = provider.newInstance("Cipher", "AES/GCM/NoPadding")
  │       return new Cipher(spi, provider, "AES/GCM/NoPadding")
  │
  └─ throw NoSuchAlgorithmException("no such algorithm: AES/GCM/NoPadding")
```

For OpenJDK 17, `SunJCE` provides the implementation:
- **Class**: `com.sun.crypto.provider.AESCipher$General`
- **GCM delegate**: `com.sun.crypto.provider.GaloisCounterMode`
- **AES engine**: `com.sun.crypto.provider.AESCrypt` (software) or
  `sun.security.provider.NativeGCM` (hardware, with intrinsics)

---

## 3. The Cipher Lifecycle

### State Machine

```
                   getInstance()
                        │
                        ▼
                ┌───────────────┐
                │  UNINITIALIZED │
                └───────┬───────┘
                        │ init(ENCRYPT_MODE, key, spec)
                        │ or init(DECRYPT_MODE, key, spec)
                        ▼
                ┌───────────────┐
                │  INITIALIZED  │
                └───────┬───────┘
                        │ update(data)  [optional, for streaming]
                        │ doFinal(data) [required, finalizes operation]
                        ▼
                ┌───────────────┐
                │  FINALIZED    │ ──► Output: ciphertext + tag (encrypt)
                └───────────────┘         or: plaintext (decrypt)
                        │
                        │ Can call init() again to reuse the Cipher object
                        │ (but we create a new one each time for clarity)
                        ▼
                ┌───────────────┐
                │  INITIALIZED  │
                └───────────────┘
```

### Our Usage Pattern

```java
// Each encrypt()/decrypt() call follows this exact sequence:

// 1. CREATE new Cipher instance (not reused between calls for thread safety)
Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

// 2. INITIALIZE with mode, key, and IV
cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(128, iv));

// 3. PROCESS all data at once (single-shot, not streaming)
byte[] result = cipher.doFinal(plainPhoto);

// 4. Cipher object is now eligible for GC (we don't reuse it)
```

### Why Not Reuse Cipher Objects?

```
Option A (our approach): New Cipher per call
  ✅ Thread-safe (no shared mutable state)
  ✅ Simple (no synchronization needed)
  ✅ Clear lifecycle (create → use → discard)
  ❌ Slight overhead from provider lookup (~microseconds)

Option B: ThreadLocal<Cipher>
  ✅ Avoids provider lookup overhead
  ❌ Must call init() before each use (reinitialize)
  ❌ ThreadLocal can leak memory in thread pools
  ❌ More complex lifecycle management

Option C: Synchronized shared Cipher
  ❌ Serializes all encryption operations (bottleneck)
  ❌ Deadlock risk if encryption is called from callbacks
  ❌ No benefit for CPU-bound operations (GCM is already parallel internally)

Verdict: Option A is correct for our use case. The provider lookup overhead is
         negligible compared to the actual encryption time for photo-sized data.
```

---

## 4. SecretKeySpec Internals

```java
this.secretKey = new SecretKeySpec(properties.getDecodedMasterKey(), "AES");
```

### What SecretKeySpec Does

```
┌──────────────────────────────────────────────────────────────────┐
│  SecretKeySpec                                                   │
│                                                                  │
│  ┌──────────────────────┐                                       │
│  │ byte[] key           │ ← COPY of the input bytes             │
│  │ (32 bytes for AES-256)│   (the input array can be safely     │
│  │                      │    zeroed after construction)          │
│  ├──────────────────────┤                                       │
│  │ String algorithm     │ ← "AES"                               │
│  │                      │   (used by Cipher to validate         │
│  │                      │    key/algorithm compatibility)        │
│  └──────────────────────┘                                       │
│                                                                  │
│  Implements: SecretKey, KeySpec, Serializable, Destroyable       │
│                                                                  │
│  Thread safety: Effectively immutable after construction         │
│  (the internal byte[] is never exposed; getEncoded() returns     │
│  a copy each time)                                               │
└──────────────────────────────────────────────────────────────────┘
```

### Key Length → AES Variant Mapping

```
SecretKeySpec key bytes    AES variant    Rounds
──────────────────────    ────────────    ──────
16 bytes (128 bits)       AES-128         10
24 bytes (192 bits)       AES-192         12
32 bytes (256 bits)       AES-256         14     ← Our configuration
Other                     InvalidKeyException
```

The JCA automatically selects the AES variant based on the key length. There is no
separate "AES-256" algorithm name — it's always just "AES", and the key length
determines the variant.

---

## 5. GCMParameterSpec Internals

```java
new GCMParameterSpec(GCM_TAG_BITS, iv)
// GCMParameterSpec(128, 12-byte-array)
```

### What GCMParameterSpec Contains

```
┌──────────────────────────────────────────────────────────────────┐
│  GCMParameterSpec                                                │
│                                                                  │
│  ┌──────────────────────┐                                       │
│  │ int tLen = 128       │ ← Authentication tag length in BITS   │
│  │                      │   Allowed: 128, 120, 112, 104, 96     │
│  ├──────────────────────┤                                       │
│  │ byte[] iv            │ ← COPY of the IV bytes                │
│  │ (12 bytes)           │   12 bytes = 96 bits (NIST recommended)│
│  └──────────────────────┘                                       │
│                                                                  │
│  Implements: AlgorithmParameterSpec                              │
│                                                                  │
│  Purpose: Passed to Cipher.init() to configure GCM parameters   │
└──────────────────────────────────────────────────────────────────┘
```

### What Cipher.init() Does With GCMParameterSpec

```
cipher.init(ENCRYPT_MODE, key, gcmSpec)
  │
  ├─ Validate tag length (must be 96-128 in multiples of 8)
  │
  ├─ Copy IV from spec
  │
  ├─ Compute initial counter block:
  │     if IV is 12 bytes (our case):
  │       J0 = IV || 0x00000001  (simple concatenation)
  │     else:
  │       J0 = GHASH(H, {}, IV)  (hash the IV — slower, weaker bound)
  │
  ├─ Compute hash subkey:
  │     H = AES(K, 0^128)  (encrypt the all-zeros block)
  │
  ├─ Initialize CTR counter to J0 + 1
  │     (J0 itself is reserved for computing the final tag)
  │
  └─ Initialize GHASH accumulator to 0^128
```

---

## 6. SecureRandom Internals

```java
this.secureRandom = new SecureRandom();
secureRandom.nextBytes(iv);  // 12 cryptographically random bytes
```

### SecureRandom Provider Chain

```
new SecureRandom()  (default constructor)
  │
  ├─ Linux/macOS: NativePRNGNonBlocking
  │     │
  │     ├─ Reads from /dev/urandom (never blocks)
  │     ├─ Kernel maintains entropy pool from:
  │     │     - Hardware RNG (RDRAND/RDSEED on Intel)
  │     │     - Interrupt timing jitter
  │     │     - Device driver noise
  │     │     - Network packet timing
  │     └─ Automatically reseeded by kernel
  │
  ├─ Windows: Windows-PRNG
  │     │
  │     └─ Calls CryptGenRandom() (BCryptGenRandom on modern Windows)
  │         └─ Backed by Windows CNG (Cryptography Next Generation)
  │
  └─ Fallback: SHA1PRNG
        │
        └─ Software PRNG seeded from OS entropy
            (used if native implementations are unavailable)
```

### Thread Safety of SecureRandom

```
Thread 1: secureRandom.nextBytes(iv1)  ──┐
Thread 2: secureRandom.nextBytes(iv2)  ──┼─► Internally synchronized
Thread 3: secureRandom.nextBytes(iv3)  ──┘   (no data corruption, no
                                              repeated sequences)

Performance note:
  - The internal synchronization means high-contention scenarios
    (1000+ concurrent encrypt() calls) may bottleneck on SecureRandom.
  - Mitigation: use ThreadLocalRandom for non-crypto purposes,
    or ThreadLocal<SecureRandom> for extreme throughput.
  - For photo encryption (IO-bound, not CPU-bound), this is not an issue.
```

---

## 7. Hardware Acceleration (AES-NI)

### What is AES-NI?

AES-NI (Advanced Encryption Standard New Instructions) is a set of CPU instructions
added to Intel and AMD processors starting in 2010. They perform AES round operations
directly in hardware.

```
Key AES-NI Instructions:
  AESENC     — Perform one AES encryption round
  AESENCLAST — Perform the final AES encryption round
  AESDEC     — Perform one AES decryption round
  AESDECLAST — Perform the final AES decryption round
  AESKEYGENASSIST — Assist in AES key expansion
  PCLMULQDQ  — Carry-less multiplication (used by GHASH in GCM)
```

### Performance Impact

```
                          Without AES-NI    With AES-NI     Speedup
                          ──────────────    ───────────     ───────
AES-256 encryption        ~200 MB/s        ~4,000 MB/s     ~20x
GCM auth tag (GHASH)      ~500 MB/s        ~10,000 MB/s    ~20x
Combined AES-256-GCM      ~150 MB/s        ~3,000 MB/s     ~20x

For a 10 MB photo:
  Without AES-NI:  ~67 ms
  With AES-NI:     ~3.3 ms
```

### How JCA Uses AES-NI

```
Your Code
  │
  ▼
Cipher.doFinal(plaintext)
  │
  ▼
GaloisCounterMode.doFinal()        (Java, SunJCE)
  │
  ├─► AES encryption rounds:
  │     AESCRYPT.encryptBlock()     (Java)
  │       │
  │       ▼
  │     HotSpot JIT Intrinsic      (C++ in JVM)
  │       │
  │       ▼
  │     AESENC / AESENCLAST        (CPU instruction, single clock cycle per round)
  │
  └─► GHASH computation:
        GHASH.update()              (Java)
          │
          ▼
        HotSpot JIT Intrinsic      (C++ in JVM)
          │
          ▼
        PCLMULQDQ                  (CPU carry-less multiply instruction)
```

The JVM's JIT compiler recognizes `AESCrypt.encryptBlock()` and `GHASH.update()` as
"intrinsic" methods and replaces them with hand-optimized machine code that uses
AES-NI and PCLMULQDQ instructions. This happens transparently — no code changes needed.

### Checking AES-NI Availability

```bash
# Linux: check CPU flags
grep -o 'aes' /proc/cpuinfo | head -1
# Output: "aes" if AES-NI is available

# macOS: check CPU features
sysctl -a | grep -i aes
# Output: "hw.optional.aes: 1" if available

# Java: enable intrinsic logging (debug)
java -XX:+PrintCompilation -XX:+UnlockDiagnosticVMOptions -XX:+PrintIntrinsics ... 2>&1 | grep -i aes
```

---

## 8. JCA Class Diagram for Our Service

```
┌─────────────────────────────────────────────────────────────────────────────────┐
│                           OUR APPLICATION CODE                                 │
│                                                                                │
│  ┌────────────────────────────┐    ┌──────────────────────┐                    │
│  │  PhotoEncryptionService    │───►│  CryptoProperties    │                    │
│  │                            │    │  (master key config) │                    │
│  │  - secretKey: SecretKeySpec│    └──────────────────────┘                    │
│  │  - secureRandom: Secure... │                                               │
│  │  + encrypt(byte[]): byte[] │                                               │
│  │  + decrypt(byte[]): byte[] │                                               │
│  └────────┬──────────┬────────┘                                               │
│           │          │                                                         │
└───────────┼──────────┼─────────────────────────────────────────────────────────┘
            │          │
┌───────────┼──────────┼─────────────────────────────────────────────────────────┐
│           │  JCA API │LAYER                                                    │
│           │          │                                                         │
│           ▼          ▼                                                         │
│  ┌──────────────┐  ┌──────────────────┐  ┌────────────────────┐               │
│  │    Cipher     │  │  SecureRandom    │  │  SecretKeySpec     │               │
│  │              │  │                  │  │                    │               │
│  │ getInstance()│  │ nextBytes(iv)    │  │ (wraps 32-byte     │               │
│  │ init()       │  │                  │  │  key + "AES")      │               │
│  │ doFinal()    │  │                  │  │                    │               │
│  └──────┬───────┘  └────────┬─────────┘  └────────────────────┘               │
│         │                   │                                                  │
│         │          ┌────────┴──────────┐                                       │
│         │          │ GCMParameterSpec  │                                       │
│         │          │ (tLen=128, IV)    │                                       │
│         │          └──────────────────┘                                        │
└─────────┼──────────────────────────────────────────────────────────────────────┘
          │
┌─────────┼──────────────────────────────────────────────────────────────────────┐
│         │  JCA PROVIDER LAYER (SunJCE)                                         │
│         ▼                                                                      │
│  ┌──────────────────────────┐     ┌────────────────────────┐                   │
│  │  GaloisCounterMode       │────►│  AESCrypt              │                   │
│  │  (CipherSpi impl)       │     │  (AES block cipher)    │                   │
│  │                          │     │                        │                   │
│  │  - CTR mode logic        │     │  - Key expansion       │                   │
│  │  - GHASH computation     │     │  - 14-round encrypt    │                   │
│  │  - Tag generation/verify │     │  - 14-round decrypt    │                   │
│  └──────────────────────────┘     └───────────┬────────────┘                   │
│                                               │                                │
└───────────────────────────────────────────────┼────────────────────────────────┘
                                                │
┌───────────────────────────────────────────────┼────────────────────────────────┐
│                                               │  HARDWARE LAYER                │
│                                               ▼                                │
│                                     ┌────────────────────┐                     │
│                                     │  AES-NI / PCLMULQDQ│                     │
│                                     │  (CPU instructions) │                     │
│                                     │                    │                     │
│                                     │  AESENC (per round)│                     │
│                                     │  PCLMULQDQ (GHASH) │                     │
│                                     └────────────────────┘                     │
│                                                                                │
└────────────────────────────────────────────────────────────────────────────────┘
```

### Complete Call Stack (Encrypt)

```
PhotoEncryptionService.encrypt(plainPhoto)
  │
  ├─ SecureRandom.nextBytes(iv)
  │     └─ NativePRNGNonBlocking.engineNextBytes()
  │           └─ read(/dev/urandom, 12)                    [OS system call]
  │
  ├─ Cipher.getInstance("AES/GCM/NoPadding")
  │     └─ Provider.getService("Cipher", "AES/GCM/NoPadding")
  │           └─ returns SunJCE's GaloisCounterMode.class
  │
  ├─ Cipher.init(ENCRYPT_MODE, secretKey, gcmSpec)
  │     └─ GaloisCounterMode.engineInit(mode, key, spec)
  │           ├─ AESCrypt.init(key.getEncoded())
  │           │     └─ Key expansion: 32 bytes → 15 round keys      [AES-NI AESKEYGENASSIST]
  │           ├─ Compute H = AES(K, 0^128)                          [AES-NI AESENC×14]
  │           └─ Compute J0 = IV || 0x00000001
  │
  └─ Cipher.doFinal(plainPhoto)
        └─ GaloisCounterMode.engineDoFinal(input)
              ├─ for each 16-byte block:
              │     ├─ counter++
              │     ├─ keystream = AES(K, counter)                   [AES-NI AESENC×14]
              │     ├─ ciphertext_block = plaintext_block XOR keystream
              │     └─ GHASH.update(ciphertext_block)                [PCLMULQDQ]
              │
              ├─ tag = GHASH.digest() XOR AES(K, J0)                [AES-NI + XOR]
              │
              └─ return ciphertext || tag
```
