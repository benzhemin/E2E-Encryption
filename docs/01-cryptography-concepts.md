# 01 — Cryptography Concepts

Everything you need to understand before reading the code. No code in this document — just concepts, analogies, and math intuition.

---

## 1.1 The Two Families of Encryption

### Symmetric Encryption (One Key)

```
Same key encrypts and decrypts.

  Alice                                         Bob
  ┌───────────┐    ciphertext     ┌───────────┐
  │ KEY = 🔑  │ ──────────────►   │ KEY = 🔑  │
  │ encrypt() │                   │ decrypt() │
  └───────────┘                   └───────────┘

  Problem: How does Bob get the 🔑 without Eve seeing it?
```

**Algorithms:** AES-128, AES-256, ChaCha20
**Speed:** Very fast (hardware-accelerated on modern CPUs)
**Key size:** 128–256 bits
**Used for:** Bulk data encryption (files, photos, database fields)

### Asymmetric Encryption (Key Pair)

```
Different keys for encrypt vs decrypt.

  Alice                                         Bob
  ┌──────────────┐  ciphertext  ┌──────────────────┐
  │ Bob's PUBLIC  │ ──────────► │ Bob's PRIVATE key │
  │ key (anyone   │             │ (only Bob has it) │
  │ can have it)  │             │                   │
  │ encrypt()     │             │ decrypt()         │
  └──────────────┘              └──────────────────┘

  Anyone can encrypt TO Bob. Only Bob can decrypt.
```

**Algorithms:** RSA, ECDH, ECDSA, Ed25519
**Speed:** 100–1000x slower than symmetric
**Key size:** 256 bits (EC) or 2048+ bits (RSA)
**Used for:** Key exchange, digital signatures, authentication

### Why We Need Both

Asymmetric encryption is too slow for bulk data (a 5 MB photo). Symmetric encryption is fast but has the key distribution problem. The standard solution: **use asymmetric crypto to agree on a symmetric key, then use that symmetric key for the actual data.**

This is exactly what TLS does, and exactly what our ECDH + AES-GCM protocol does.

---

## 1.2 Diffie-Hellman Key Agreement

### The Core Insight

Two parties can independently compute the **same shared secret** by exchanging only public values. No secret ever crosses the wire.

### The Paint-Mixing Analogy

```
Public color (known to everyone): YELLOW

  Alice                                    Bob
  ┌─────────────────────┐                ┌─────────────────────┐
  │ Picks SECRET: RED    │                │ Picks SECRET: BLUE   │
  │                      │                │                      │
  │ Mixes: YELLOW + RED  │                │ Mixes: YELLOW + BLUE │
  │ Result: ORANGE       │── exchange ──► │                      │
  │                      │◄── exchange ── │ Result: GREEN        │
  │                      │                │                      │
  │ Takes GREEN          │                │ Takes ORANGE         │
  │ Adds own RED secret  │                │ Adds own BLUE secret │
  │ Gets: BROWN          │                │ Gets: BROWN          │
  └─────────────────────┘                └─────────────────────┘

  Eve sees: YELLOW, ORANGE, GREEN
  Eve cannot compute: BROWN (un-mixing paint is impossible)
```

### The Math Version (Classical DH)

```
Public parameters: prime p, generator g

  Alice:                              Bob:
  Pick random a                       Pick random b
  Compute A = g^a mod p               Compute B = g^b mod p
  Send A ─────────────────────►
          ◄───────────────────── Send B

  Compute: B^a mod p                  Compute: A^b mod p
         = (g^b)^a mod p                     = (g^a)^b mod p
         = g^(ab) mod p                      = g^(ab) mod p
                    ▲                                  ▲
                    └──── SAME shared secret ───────────┘

  Eve sees: g, p, A, B
  Eve needs: a or b (the Discrete Logarithm Problem — believed infeasible for large p)
```

### Why "Agreement" Not "Exchange"

The term is "key **agreement**" (not "key exchange") because **no key is ever transmitted**. Both parties independently derive the same value. This is a fundamental distinction — there is no moment where a key travels over any channel.

---

## 1.3 Elliptic Curve Cryptography (ECC)

### Why Elliptic Curves?

Classical DH uses modular exponentiation (`g^a mod p`). Elliptic Curve DH (ECDH) uses point multiplication on a curve. The advantage: **same security level with much smaller keys.**

| Security Level | RSA Key Size | EC Key Size | Ratio |
|---------------|-------------|-------------|-------|
| 80-bit        | 1024 bits   | 160 bits    | 6.4x  |
| 128-bit       | 3072 bits   | 256 bits    | 12x   |
| 256-bit       | 15360 bits  | 512 bits    | 30x   |

For equivalent security to RSA-3072, we need only a 256-bit EC key. Smaller keys = faster computation, less bandwidth, less storage.

### What IS an Elliptic Curve?

An elliptic curve is a set of points (x, y) satisfying:

```
y² = x³ + ax + b   (over a finite field)
```

Visualizing on the real numbers (the actual crypto uses a finite field, but the shape helps intuition):

```
        y
        │       ╭──╮
        │      ╱    ╲
        │    ╱        ╲
        │  ╱            ╲
  ──────┼╱───────────────╲────── x
        │╲              ╱
        │  ╲          ╱
        │    ╲      ╱
        │      ╲──╱
        │
```

### Point Addition (The Key Operation)

You can "add" two points on the curve to get a third point:

```
To add P + Q:
  1. Draw a line through P and Q
  2. The line intersects the curve at a third point R'
  3. Reflect R' across the x-axis to get R = P + Q

           y
           │    P ●
           │      ╲
           │       ╲   ● Q
           │        ╲╱
     ──────┼─────────●──────── x
           │         R' (intersection)
           │
           │         ● R = P + Q  (reflected)
```

### Point Multiplication (Scalar × Point)

"Multiplying" a point by a number means repeated addition:

```
n × G = G + G + G + ... + G   (n times)

  Where:
    G = a fixed "generator" point on the curve (publicly known)
    n = a random integer (your private key)
    n × G = your public key (a point on the curve)
```

**The hard problem:** Given `G` and `nG`, find `n`. This is the **Elliptic Curve Discrete Logarithm Problem (ECDLP)**. For P-256, the best known algorithms require ~2¹²⁸ operations — computationally infeasible.

### P-256 Specifically

P-256 (also `secp256r1` or `prime256v1`) is a NIST-standardized curve:

```
Parameters:
  p (field prime) = 2²⁵⁶ - 2²²⁴ + 2¹⁹² + 2⁹⁶ - 1
  a = -3
  b = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
  G = (Gx, Gy) — a specific generator point
  n (order) = how many points on the curve ≈ 2²⁵⁶

Key sizes:
  Private key: 256-bit integer (32 bytes)
  Public key:  Two 256-bit coordinates (x, y) = 64 bytes uncompressed
```

Native support: Java JCA (`secp256r1`), Web Crypto API (`P-256`), OpenSSL, every TLS library.

---

## 1.4 ECDH — Putting It Together

```
ECDH on P-256:

  Alice (client):                        Bob (server):
  ───────────────                        ──────────────
  Pick random a (256 bits)               Pick random b (256 bits)
  Compute A = a × G (public key)        Compute B = b × G (public key)

  Exchange public keys A and B

  Compute: a × B                         Compute: b × A
         = a × (b × G)                          = b × (a × G)
         = (a·b) × G                            = (b·a) × G
         = (a·b) × G                            = (a·b) × G   ← SAME!
            ▲                                        ▲
            └──────── shared secret point ───────────┘

  shared_secret = x-coordinate of (a·b) × G  (32 bytes)
```

**What's transmitted:** Only the public keys `A` and `B` (points on the curve).
**What's computed locally:** The shared secret `(a·b) × G`.
**What Eve can see:** `G`, `A`, `B` — but cannot compute `a·b` without solving ECDLP.

---

## 1.5 Why HKDF (Key Derivation)

The raw x-coordinate from ECDH is not suitable as a direct encryption key because:

1. **Not uniformly random** — it's constrained to be a valid x-coordinate on P-256
2. **Biased bit distribution** — some bit patterns are impossible
3. **No domain separation** — same key pair used in different contexts would derive the same secret

**HKDF** (HMAC-based Key Derivation Function, RFC 5869) fixes all three:

```
HKDF has two phases:

  EXTRACT:  Concentrate entropy into a pseudorandom key (PRK)
            PRK = HMAC(salt, input_key_material)

  EXPAND:   Stretch PRK into desired output length
            T(1) = HMAC(PRK, info || 0x01)
            T(2) = HMAC(PRK, T(1) || info || 0x02)
            ...
            output = T(1) || T(2) || ... (truncated)
```

The `salt` parameter provides domain separation (different salt = different key even from same ECDH output). The `info` parameter binds the key to a specific protocol context.

In our system:
- **salt** = sessionId (UUID string as UTF-8 bytes) — each session derives a unique key
- **info** = `"photo-enc-v1"` — binds to this specific protocol version

---

## 1.6 AES-256-GCM — Authenticated Encryption

### Why "Authenticated"?

Regular encryption (AES-CBC, AES-CTR) only provides **confidentiality** — an attacker can't read the data, but they CAN modify it without detection. A bit-flip in the ciphertext produces a predictable bit-flip in the plaintext.

**Authenticated encryption** provides both:
- **Confidentiality:** can't read the plaintext
- **Integrity:** can't modify the ciphertext without detection

### How GCM Works

```
GCM = CTR mode encryption + GHASH authentication

  Inputs:
    key       (32 bytes for AES-256)
    iv/nonce  (12 bytes — random, unique per encryption)
    plaintext (arbitrary length)

  Process:
    1. CTR mode: generate keystream, XOR with plaintext → ciphertext
    2. GHASH: polynomial hash over ciphertext → authentication tag

  Outputs:
    ciphertext   (same length as plaintext)
    auth_tag     (16 bytes) — appended to ciphertext
```

### The Authentication Tag

```
During encryption:
  tag = GHASH(ciphertext_blocks) ⊕ AES(key, iv||0x00000001)

During decryption:
  1. Recompute the expected tag from the received ciphertext
  2. Compare with the received tag (constant-time!)
  3. If mismatch → REJECT (throw exception, return error)
  4. If match → proceed to decrypt

  Even flipping ONE BIT of ciphertext → tag mismatch → detected!
```

### Why 12-Byte IV?

GCM is optimized for 96-bit (12-byte) IVs. Other sizes work but require an extra GHASH computation. With 12 bytes:

```
Counter construction:
  counter_0 = IV || 0x00000001   (for auth tag encryption)
  counter_1 = IV || 0x00000002   (for first plaintext block)
  counter_2 = IV || 0x00000003   (for second block)
  ...
```

**Critical rule:** Never reuse (key, IV) pair. With our ephemeral ECDH keys (new key per session) + random IV, collision probability is negligible.

---

## 1.7 JWK — JSON Web Key (RFC 7517)

Public keys need to travel from server to browser as JSON. JWK is the standard format:

```json
{
  "kty": "EC",       // Key Type: Elliptic Curve
  "crv": "P-256",    // Curve: NIST P-256
  "x": "base64url",  // x-coordinate of the EC point
  "y": "base64url"   // y-coordinate of the EC point
}
```

**base64url** differs from standard base64:
- `+` → `-`
- `/` → `_`
- No `=` padding

Each coordinate is exactly 32 bytes (256 bits for P-256), which encodes to 43 base64url characters.

---

## 1.8 Forward Secrecy

**Definition:** Compromising a long-term key does not compromise past session keys.

```
WITHOUT forward secrecy (e.g., static RSA):
  Session 1: encrypted with server's RSA key
  Session 2: encrypted with server's RSA key
  ...
  Attacker obtains server's RSA private key → decrypts ALL past sessions

WITH forward secrecy (ephemeral ECDH):
  Session 1: encrypted with ephemeral key A₁
  Session 2: encrypted with ephemeral key A₂
  ...
  Attacker obtains key A₁ → decrypts ONLY session 1
  Keys A₂, A₃, ... are independent and already discarded
```

Our system achieves forward secrecy because:
- Both client and server generate **fresh** ECDH key pairs per session
- Server key pairs are stored only in memory, deleted after single use
- Client key pairs exist only in browser memory during the session, never persisted

---

## 1.9 Concept Summary

```
Putting it all together — why each piece exists:

  ECDH P-256        →  Agree on a shared secret without transmitting it
  HKDF-SHA256       →  Transform the raw ECDH output into a proper AES key
  AES-256-GCM       →  Encrypt the photo (confidentiality + integrity)
  JWK               →  Serialize public keys as JSON for HTTP transport
  Ephemeral keys    →  Forward secrecy (new keys per session, discarded after)
  Session ID as salt →  Domain separation (each session derives a unique key)
  Single-use sessions → Replay protection (key consumed on first use)
```

**Next:** [02 — Architecture Overview](./02-architecture-overview.md) — how these concepts map to actual components.
