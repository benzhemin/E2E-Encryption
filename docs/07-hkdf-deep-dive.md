# 07 — HKDF Deep Dive

RFC 5869 internals, why raw ECDH output isn't safe, parameter matching between platforms, and a worked numerical example.

---

## 7.1 Why Not Use Raw ECDH Output Directly?

The ECDH shared secret is the x-coordinate of a point on the P-256 curve. While it looks like 32 random bytes, it has problems:

### Problem 1: Not Uniformly Random

```
Random 32 bytes:    Each of 2²⁵⁶ possible values is equally likely.

ECDH x-coordinate:  Only ~50% of possible 256-bit values are valid
                     x-coordinates on P-256. The rest have no
                     corresponding y satisfying y² = x³ + ax + b (mod p).

Result: An attacker can statistically distinguish an ECDH output
from truly random data. While this alone doesn't break security,
it violates the assumption that AES keys should be uniform.
```

### Problem 2: No Domain Separation

```
If the same ECDH key pair were used in two protocols:

  Protocol A: AES key = raw ECDH output
  Protocol B: AES key = raw ECDH output   ← SAME KEY!

An attacker who breaks Protocol A also breaks Protocol B.

With HKDF:
  Protocol A: AES key = HKDF(ECDH, salt=..., info="protocol-A")
  Protocol B: AES key = HKDF(ECDH, salt=..., info="protocol-B")  ← DIFFERENT KEY

Each protocol gets its own key even from the same shared secret.
```

### Problem 3: No Session Separation

```
Without HKDF, if two sessions happened to use the same ECDH output
(astronomically unlikely but not impossible):

  Session 1: AES key = raw ECDH output
  Session 2: AES key = raw ECDH output   ← SAME KEY with different IVs

With HKDF salt=sessionId:
  Session 1: AES key = HKDF(ECDH, salt="session-1-uuid", ...)
  Session 2: AES key = HKDF(ECDH, salt="session-2-uuid", ...)  ← DIFFERENT KEY
```

---

## 7.2 RFC 5869 — Extract-Then-Expand

HKDF operates in two logical phases:

```
┌──────────────────────────────────────────────────────────────────┐
│                                                                   │
│  PHASE 1: EXTRACT                                                 │
│  ═══════════════                                                  │
│                                                                   │
│  Input:  IKM  (Input Keying Material) — the ECDH shared secret   │
│          salt — optional, non-secret random value                 │
│                                                                   │
│  Output: PRK  (Pseudorandom Key) — exactly 32 bytes (SHA-256)    │
│                                                                   │
│  Formula: PRK = HMAC-SHA256(key=salt, data=IKM)                  │
│                                                                   │
│  ┌────────┐     ┌────────────────────────┐     ┌─────┐          │
│  │  salt   │────►│  HMAC-SHA256           │────►│ PRK │          │
│  └────────┘     │  (salt is the HMAC key, │     │ 32B │          │
│  ┌────────┐     │   IKM is the data)      │     └─────┘          │
│  │  IKM   │────►│                         │                      │
│  └────────┘     └────────────────────────┘                       │
│                                                                   │
│  Note: salt is the HMAC KEY, IKM is the HMAC DATA.              │
│  This is counterintuitive — most people expect the opposite.     │
│  RFC 5869 Section 2.2 explains why: it allows HMAC's             │
│  key-scheduling to spread the salt's entropy across the           │
│  internal state before processing the IKM.                        │
│                                                                   │
│  If salt is empty: use zeros of length HashLen (32 for SHA-256)  │
│                                                                   │
├──────────────────────────────────────────────────────────────────┤
│                                                                   │
│  PHASE 2: EXPAND                                                  │
│  ═══════════════                                                  │
│                                                                   │
│  Input:  PRK    — from Extract phase                              │
│          info   — context/application-specific string             │
│          length — desired output length in bytes                  │
│                                                                   │
│  Output: OKM (Output Keying Material) — 'length' bytes           │
│                                                                   │
│  Formula:                                                         │
│    N = ceil(length / HashLen)                                    │
│    T(0) = empty string                                           │
│    T(1) = HMAC-SHA256(PRK, T(0) || info || 0x01)                │
│    T(2) = HMAC-SHA256(PRK, T(1) || info || 0x02)                │
│    ...                                                            │
│    T(N) = HMAC-SHA256(PRK, T(N-1) || info || 0xNN)              │
│    OKM  = T(1) || T(2) || ... || T(N), truncated to length      │
│                                                                   │
│  For our case (32 bytes output, SHA-256 = 32 byte hash):         │
│    N = 1  (only one HMAC iteration needed!)                      │
│    T(1) = HMAC-SHA256(PRK, "" || "photo-enc-v1" || 0x01)        │
│    OKM  = T(1)  (no truncation needed, already 32 bytes)        │
│                                                                   │
└──────────────────────────────────────────────────────────────────┘
```

---

## 7.3 Parameter Matching: Java vs Web Crypto

The derived key will only match if every single parameter is identical:

```
┌─────────────┬────────────────────────────────┬────────────────────────────────┐
│ Parameter   │ Java (KeyExchangeService)      │ Web Crypto (cryptoService.ts)  │
├─────────────┼────────────────────────────────┼────────────────────────────────┤
│ IKM source  │ KeyAgreement.generateSecret()  │ crypto.subtle.deriveBits()     │
│             │ Returns byte[] (x-coordinate)  │ Returns ArrayBuffer (x-coord)  │
│             │ SAME bytes from same EC math    │ SAME bytes from same EC math   │
├─────────────┼────────────────────────────────┼────────────────────────────────┤
│ Hash        │ "HmacSHA256" (manual HKDF)     │ hash: 'SHA-256' (built-in)    │
│             │ HMAC with SHA-256              │ HKDF with SHA-256              │
├─────────────┼────────────────────────────────┼────────────────────────────────┤
│ Salt        │ sessionId.getBytes(UTF_8)      │ TextEncoder.encode(sessionId)  │
│             │ Both produce identical UTF-8   │ Both produce identical UTF-8    │
│             │ bytes for the same string      │ bytes for the same string       │
├─────────────┼────────────────────────────────┼────────────────────────────────┤
│ Info        │ "photo-enc-v1".getBytes(UTF_8) │ TextEncoder.encode(            │
│             │                                │   'photo-enc-v1')              │
│             │ = [0x70,0x68,0x6f,0x74,0x6f,   │ = [0x70,0x68,0x6f,0x74,0x6f,  │
│             │    0x2d,0x65,0x6e,0x63,0x2d,   │    0x2d,0x65,0x6e,0x63,0x2d,  │
│             │    0x76,0x31]                   │    0x76,0x31]                  │
│             │ (12 bytes, identical)           │ (12 bytes, identical)          │
├─────────────┼────────────────────────────────┼────────────────────────────────┤
│ Length      │ AES_KEY_LENGTH = 32 (bytes)    │ { length: 256 } (bits)         │
│             │ 32 bytes = 256 bits            │ 256 bits = 32 bytes            │
│             │ SAME (different unit notation)  │ SAME (different unit notation) │
└─────────────┴────────────────────────────────┴────────────────────────────────┘
```

**Common pitfall:** Java specifies length in BYTES (32), Web Crypto in BITS (256). Same value, different units. Getting this wrong would silently produce different keys.

---

## 7.4 Worked Numerical Example

Using concrete (simplified) values to trace the computation:

```
GIVEN:
  ECDH shared secret (IKM) = 0xABCD...1234  (32 bytes)
  sessionId = "sess-001"
  info = "photo-enc-v1"

EXTRACT PHASE:
  salt = UTF-8("sess-001") = [0x73,0x65,0x73,0x73,0x2D,0x30,0x30,0x31]  (8 bytes)

  PRK = HMAC-SHA256(
    key  = [0x73,0x65,0x73,0x73,0x2D,0x30,0x30,0x31],   // "sess-001"
    data = [0xAB,0xCD,...,0x12,0x34]                       // ECDH shared secret
  )
  PRK = [32 bytes of pseudorandom output]

  Note: HMAC-SHA256 internally:
    1. If key < 64 bytes: pad with zeros to 64 bytes
    2. Compute: SHA256((key ⊕ opad) || SHA256((key ⊕ ipad) || data))
    3. Result: 32 bytes

EXPAND PHASE:
  N = ceil(32 / 32) = 1  (only one iteration!)

  T(1) = HMAC-SHA256(
    key  = PRK,                                            // from Extract
    data = [                                               // T(0) || info || 0x01
      /* T(0) is empty */
      0x70,0x68,0x6F,0x74,0x6F,0x2D,0x65,0x6E,0x63,0x2D,0x76,0x31,  // "photo-enc-v1"
      0x01                                                  // counter = 1
    ]
  )
  T(1) = [32 bytes = our AES-256 key!]

  OKM = T(1)  (no truncation needed)

RESULT:
  aesKey = 32 bytes derived deterministically from (ECDH output + sessionId + "photo-enc-v1")

  Both client and server compute this independently and get the SAME 32 bytes.
```

---

## 7.5 Java Implementation Annotated

```java
// KeyExchangeService.java lines 75-104

private byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) {
    // ── EXTRACT ──────────────────────────────────────────────
    Mac extractMac = Mac.getInstance("HmacSHA256");
    // Salt is the HMAC key (per RFC 5869, not the data!)
    extractMac.init(new SecretKeySpec(
        salt.length > 0 ? salt : new byte[32],  // empty salt → 32 zero bytes
        "HmacSHA256"
    ));
    byte[] prk = extractMac.doFinal(ikm);  // PRK = HMAC(salt, IKM)
    // prk is now 32 bytes of concentrated entropy

    // ── EXPAND ───────────────────────────────────────────────
    Mac expandMac = Mac.getInstance("HmacSHA256");
    expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));  // PRK is the HMAC key

    int hashLen = 32;                                       // SHA-256 output length
    int n = (int) Math.ceil((double) length / hashLen);     // number of blocks needed
    byte[] okm = new byte[n * hashLen];                     // output buffer
    byte[] t = new byte[0];                                 // T(0) = empty

    for (int i = 1; i <= n; i++) {
        expandMac.reset();           // reuse the Mac instance (same key)
        expandMac.update(t);         // T(i-1) — previous block output
        expandMac.update(info);      // context string
        expandMac.update((byte) i);  // counter (1-byte, so max 255 blocks)
        t = expandMac.doFinal();     // T(i) = HMAC(PRK, T(i-1) || info || i)
        System.arraycopy(t, 0, okm, (i - 1) * hashLen, hashLen);
    }

    return Arrays.copyOf(okm, length);  // truncate to requested length
}
```

For our use case (length=32, hashLen=32), the loop runs exactly once (n=1):
- `T(0) = []` (empty)
- `T(1) = HMAC(PRK, [] || "photo-enc-v1" || 0x01)` = 32 bytes
- Return 32 bytes — no truncation needed

---

## 7.6 Web Crypto Equivalent

```typescript
// cryptoService.ts lines 45-61

// Import ECDH output as HKDF input key material
const hkdfKey = await crypto.subtle.importKey(
  'raw', sharedBits, 'HKDF', false, ['deriveKey']
);

// Derive AES key via HKDF
const aesKey = await crypto.subtle.deriveKey(
  {
    name: 'HKDF',
    hash: 'SHA-256',
    salt: new TextEncoder().encode(sessionId),     // UTF-8 bytes
    info: new TextEncoder().encode('photo-enc-v1') // UTF-8 bytes
  },
  hkdfKey,
  { name: 'AES-GCM', length: 256 },  // output: AES-256 key
  false,                               // non-extractable
  ['encrypt']                          // usage
);
```

Web Crypto performs both Extract and Expand phases internally — the API is a single `deriveKey` call. The browser's native implementation is equivalent to the Java code above.

**Next:** [08 — Security Analysis](./08-security-analysis.md)
