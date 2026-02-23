# 01 — Cryptography Concepts & Principles

> This document explains the foundational cryptographic concepts behind the Photo Encryption
> Service, starting from first principles and building up to why AES-256-GCM was chosen.

---

## Table of Contents

1. [What is Encryption?](#1-what-is-encryption)
2. [Symmetric vs Asymmetric Encryption](#2-symmetric-vs-asymmetric-encryption)
3. [Block Ciphers and AES](#3-block-ciphers-and-aes)
4. [Modes of Operation](#4-modes-of-operation)
5. [Authenticated Encryption (AEAD)](#5-authenticated-encryption-aead)
6. [Why AES-256-GCM?](#6-why-aes-256-gcm)
7. [Key Concepts Glossary](#7-key-concepts-glossary)

---

## 1. What is Encryption?

Encryption is the process of transforming readable data (**plaintext**) into an unreadable
form (**ciphertext**) using a mathematical algorithm and a secret **key**. Only someone
possessing the correct key can reverse the process (**decryption**) to recover the original
plaintext.

```
┌───────────┐     key + algorithm     ┌────────────┐
│ Plaintext │ ──────────────────────► │ Ciphertext │
│ (photo)   │                         │ (garbage)  │
└───────────┘                         └────────────┘
                                            │
                                            │ key + algorithm (reverse)
                                            ▼
                                      ┌───────────┐
                                      │ Plaintext │
                                      │ (photo)   │
                                      └───────────┘
```

### Properties we need:

| Property           | Meaning                                                    |
|--------------------|------------------------------------------------------------|
| **Confidentiality** | Only authorized parties can read the data                  |
| **Integrity**       | Any modification to the ciphertext is detectable           |
| **Authenticity**    | The ciphertext was produced by someone with the correct key |

Traditional encryption (like AES-CBC) only provides **confidentiality**. Our chosen mode,
AES-GCM, provides all three — this is called **Authenticated Encryption**.

---

## 2. Symmetric vs Asymmetric Encryption

### Symmetric Encryption

- **One key** is used for both encryption and decryption.
- The sender and receiver must share the same secret key.
- Fast — suitable for encrypting large data like photos.
- Examples: AES, ChaCha20, 3DES.

```
         Shared Secret Key (K)
              │
    ┌─────────┴─────────┐
    ▼                   ▼
 Encrypt(K, P) → C    Decrypt(K, C) → P
```

### Asymmetric Encryption

- **Two keys**: a public key (for encryption) and a private key (for decryption).
- Slow — typically 100-1000x slower than symmetric encryption.
- Used for key exchange, digital signatures, not bulk data encryption.
- Examples: RSA, ECDH, Ed25519.

### Why This Service Uses Symmetric Encryption

Photos are large binary files (often megabytes). Symmetric encryption (AES) is the only
practical choice for bulk data encryption due to its speed:

| Algorithm       | Throughput (approx.)     |
|-----------------|--------------------------|
| AES-256-GCM     | ~1-4 GB/s (with AES-NI)  |
| RSA-2048        | ~0.5 MB/s                |
| ChaCha20-Poly1305| ~1-2 GB/s               |

Since the service manages its own key (server-side), there is no key exchange problem,
making symmetric encryption ideal.

---

## 3. Block Ciphers and AES

### What is a Block Cipher?

A block cipher encrypts data in fixed-size **blocks**. AES processes data in **128-bit
(16-byte) blocks**. If the data doesn't align to 16 bytes, it must be padded — unless
the mode of operation handles this (GCM does).

### AES (Advanced Encryption Standard)

- Standardized by NIST in 2001 (FIPS 197).
- Replaced DES (56-bit) and 3DES (112/168-bit).
- **Rijndael** algorithm, designed by Joan Daemen and Vincent Rijmen.
- Three key sizes: **128**, **192**, or **256** bits.
- All three are considered secure; 256-bit provides the highest security margin.

### Why AES-256 (not AES-128)?

| Property           | AES-128               | AES-256               |
|--------------------|-----------------------|-----------------------|
| Key size           | 128 bits (16 bytes)   | 256 bits (32 bytes)   |
| Rounds             | 10                    | 14                    |
| Security level     | 128-bit               | 256-bit               |
| Performance        | ~5% faster            | Baseline              |
| Quantum resistance | ~64-bit (Grover's)    | ~128-bit (Grover's)   |

AES-256 provides:
- **Post-quantum safety margin**: Grover's algorithm halves the effective key strength.
  AES-256 retains 128-bit security even against quantum computers.
- **Compliance**: Many standards (FIPS 140-2, HIPAA, PCI-DSS) require or recommend 256-bit.
- **Negligible performance cost**: The 4 extra rounds add ~5% overhead, invisible for photo-
  sized data.

### AES Internal Structure (Simplified)

Each round of AES applies four transformations to the 128-bit state:

```
┌──────────────────────────────────────────────────────┐
│  Round (repeated 14 times for AES-256)               │
│                                                      │
│  1. SubBytes    — Non-linear byte substitution       │
│                   (confusion via S-box lookup)        │
│  2. ShiftRows   — Cyclic row shift                   │
│                   (diffusion across columns)          │
│  3. MixColumns  — Matrix multiplication in GF(2^8)   │
│                   (diffusion within columns)          │
│  4. AddRoundKey — XOR with round-derived subkey       │
│                   (key mixing)                        │
└──────────────────────────────────────────────────────┘
```

The final round omits MixColumns. The initial round is just an AddRoundKey.

---

## 4. Modes of Operation

A block cipher alone can only encrypt one 16-byte block. To encrypt arbitrary-length data,
we need a **mode of operation** that defines how blocks are chained together.

### Common Modes

| Mode | Full Name                        | Confidentiality | Integrity | Parallelizable | Padding Needed |
|------|----------------------------------|:-:|:-:|:-:|:-:|
| ECB  | Electronic Codebook              | Weak | No  | Yes | Yes |
| CBC  | Cipher Block Chaining            | Yes  | No  | Dec only | Yes |
| CTR  | Counter                          | Yes  | No  | Yes | No  |
| GCM  | Galois/Counter Mode              | Yes  | Yes | Yes | No  |
| CCM  | Counter with CBC-MAC             | Yes  | Yes | No  | No  |

### Why NOT ECB?

ECB encrypts each block independently with the same key. Identical plaintext blocks produce
identical ciphertext blocks, leaking patterns:

```
Original Image:          ECB-Encrypted:         GCM-Encrypted:
┌──────────────┐        ┌──────────────┐       ┌──────────────┐
│  ████████    │        │  ▓▓▓▓▓▓▓▓    │       │ ░▒▓█▒░▓▒█░▓ │
│  ██    ██    │        │  ▓▓    ▓▓    │       │ ▒░▓█░▒▓░█▒░ │
│  ████████    │        │  ▓▓▓▓▓▓▓▓    │       │ █░▒▓░█▒▓░▒█ │
│  ██          │        │  ▓▓          │       │ ░▓▒█▓░▒█▓░▒ │
│  ██          │        │  ▓▓          │       │ ▒█░▓▒█░▓▒█░ │
└──────────────┘        └──────────────┘       └──────────────┘
  Pattern visible!       Pattern STILL          Indistinguishable
                         visible!               from random noise
```

This is the famous "ECB Penguin" problem. ECB is **never** suitable for image encryption.

### Why NOT CBC?

CBC chains blocks together (each block depends on the previous), hiding patterns. However:
- **No integrity protection** — an attacker can flip specific plaintext bits via ciphertext
  manipulation (bit-flipping attack, padding oracle attack).
- **Requires padding** — adds complexity and attack surface (POODLE, Vaudenay attacks).
- **Encryption is sequential** — cannot parallelize.

### Why GCM?

GCM (Galois/Counter Mode) combines CTR mode encryption with GHASH authentication:

```
                    ┌────────────────────────────────┐
                    │         GCM = CTR + GHASH      │
                    ├────────────────────────────────┤
                    │                                │
                    │  CTR Mode (Counter)            │
                    │  ├─ Encrypts data              │
                    │  ├─ Parallelizable             │
                    │  └─ No padding needed          │
                    │                                │
                    │  GHASH (Galois Hash)            │
                    │  ├─ Computes auth tag           │
                    │  ├─ Covers ciphertext           │
                    │  └─ Covers optional AAD         │
                    │                                │
                    │  Result: ciphertext + auth tag  │
                    └────────────────────────────────┘
```

---

## 5. Authenticated Encryption (AEAD)

### The Problem with Encryption-Only

If we only encrypt (confidentiality), an attacker can:
1. **Modify ciphertext** — the decryption produces garbage, but the system can't tell.
2. **Bit-flipping attacks** — in CTR/CBC modes, flipping a ciphertext bit flips the
   corresponding plaintext bit. An attacker can make targeted modifications.
3. **Padding oracle attacks** — in CBC mode, error messages about invalid padding leak
   information that allows full decryption without the key.

### AEAD: Authenticated Encryption with Associated Data

AEAD algorithms provide:
- **Confidentiality**: ciphertext is indistinguishable from random.
- **Integrity**: any modification to ciphertext is detected.
- **Authenticity**: only someone with the key could have produced the ciphertext.
- **Associated Data (AD)**: optional unencrypted data covered by the auth tag (e.g.,
  headers, metadata). We don't use AD in this service, but GCM supports it.

### How GCM Authentication Works

```
                         IV (12 bytes)
                              │
                              ▼
Key ──► AES-CTR Encrypt(plaintext) ──► ciphertext
              │
              └──► GHASH(ciphertext) ──► Authentication Tag (16 bytes)
                        │
                        └── Any change to ciphertext
                            invalidates the tag
```

During decryption:
1. Recompute GHASH over the received ciphertext.
2. Compare computed tag with the stored tag.
3. If they differ → **reject** (throw `AEADBadTagException` in Java).
4. If they match → decrypt and return plaintext.

The tag comparison is done in constant time to prevent timing attacks.

---

## 6. Why AES-256-GCM?

### Decision Matrix

| Criterion                 | AES-256-GCM | AES-256-CBC + HMAC | ChaCha20-Poly1305 | XChaCha20-Poly1305 |
|---------------------------|:-----------:|:-------------------:|:-----------------:|:------------------:|
| AEAD (single primitive)   | Yes         | No (2 primitives)   | Yes               | Yes                |
| JCA built-in              | Yes         | Partial             | No (needs Bouncy) | No (needs Bouncy)  |
| Hardware acceleration     | Yes (AES-NI)| Yes (AES-NI)       | No (usually)      | No (usually)       |
| NIST approved             | Yes         | Yes                 | No (IETF only)    | No                 |
| No padding needed         | Yes         | No                  | Yes               | Yes                |
| Parallelizable            | Yes         | Decrypt only        | Yes               | Yes                |
| IV size                   | 12 bytes    | 16 bytes            | 12 bytes          | 24 bytes           |
| Max data per key+IV       | ~64 GB      | No limit            | ~256 GB           | ~256 GB            |
| Spring Boot / JCA native  | Yes         | Yes                 | No                | No                 |

### Final Choice: AES-256-GCM

1. **Built into Java (JCA)** — no external dependencies (Bouncy Castle, etc.).
2. **Hardware accelerated** — Intel AES-NI, ARM AES extensions. Available on virtually
   all modern server CPUs.
3. **Single primitive** — one `Cipher` call gives both encryption and authentication.
   CBC+HMAC requires two separate operations and is easy to implement incorrectly
   (encrypt-then-MAC vs MAC-then-encrypt ordering matters).
4. **NIST SP 800-38D** — government-approved, widely audited, battle-tested.
5. **No padding** — GCM is a stream-cipher mode (CTR-based). No padding oracle attacks.

---

## 7. Key Concepts Glossary

| Term                    | Definition |
|-------------------------|------------|
| **Plaintext**           | The original unencrypted data (a photo in our case). |
| **Ciphertext**          | The encrypted (unreadable) form of the plaintext. |
| **Key**                 | A secret value that controls the encryption/decryption process. |
| **IV / Nonce**          | Initialization Vector — a random value used once per encryption to ensure identical plaintexts produce different ciphertexts. "Nonce" = Number used ONCE. |
| **Block Cipher**        | An algorithm that encrypts fixed-size blocks (AES = 128-bit blocks). |
| **Mode of Operation**   | A scheme that extends a block cipher to handle arbitrary-length data (ECB, CBC, CTR, GCM). |
| **AEAD**                | Authenticated Encryption with Associated Data — provides confidentiality, integrity, and authenticity in a single operation. |
| **GCM**                 | Galois/Counter Mode — an AEAD mode combining CTR encryption with GHASH authentication. |
| **Authentication Tag**  | A cryptographic checksum (16 bytes in our case) appended to ciphertext that detects any tampering. |
| **GHASH**               | A universal hash function based on multiplication in GF(2^128), used by GCM for computing the authentication tag. |
| **AES-NI**              | Intel's hardware instruction set for AES operations, providing ~10x speedup over software implementations. |
| **NIST**                | National Institute of Standards and Technology — U.S. agency that standardizes cryptographic algorithms. |
| **JCA**                 | Java Cryptography Architecture — Java's built-in framework for cryptographic operations. |
| **SecureRandom**        | Java's cryptographically strong random number generator, backed by the OS entropy source. |
| **Grover's Algorithm**  | A quantum algorithm that effectively halves the bit-security of symmetric keys (AES-256 → 128-bit quantum security). |
