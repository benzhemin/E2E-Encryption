# ECDH + AES-256-GCM Photo Encryption — A Learner's Deep Dive

## Table of Contents

1. [The Problem We're Solving](#1-the-problem-were-solving)
2. [Why Not Just Use a Static AES Key?](#2-why-not-just-use-a-static-aes-key)
3. [The Core Idea: Diffie-Hellman Key Agreement](#3-the-core-idea-diffie-hellman-key-agreement)
4. [Elliptic Curve Primer (P-256)](#4-elliptic-curve-primer-p-256)
5. [Full Protocol Sequence — Every Byte Explained](#5-full-protocol-sequence--every-byte-explained)
6. [Phase 1: Session Creation (Key Exchange Setup)](#6-phase-1-session-creation)
7. [Phase 2: Client-Side Encryption](#7-phase-2-client-side-encryption)
8. [Phase 3: Server-Side Decryption & Re-Encryption](#8-phase-3-server-side-decryption--re-encryption)
9. [HKDF: Why Raw ECDH Output Isn't Enough](#9-hkdf-why-raw-ecdh-output-isnt-enough)
10. [AES-256-GCM: Authenticated Encryption](#10-aes-256-gcm-authenticated-encryption)
11. [JWK Format: How Public Keys Travel as JSON](#11-jwk-format-how-public-keys-travel-as-json)
12. [Security Properties & Attack Resistance](#12-security-properties--attack-resistance)
13. [Code Walkthrough — Following the Bytes](#13-code-walkthrough--following-the-bytes)
14. [What Could Go Wrong (Common Pitfalls)](#14-what-could-go-wrong-common-pitfalls)
15. [Glossary](#15-glossary)

---

## 1. The Problem We're Solving

```
SCENARIO:
  - A user opens a React web app in their browser
  - They take a photo using their webcam
  - That photo must be sent to a Spring Boot server
  - The photo must be encrypted BEFORE it leaves the browser
  - No one intercepting the network traffic should be able to see the photo
  - Even if the server's HTTPS certificate were compromised, the photo stays safe
```

**The question:** How does the browser encrypt the photo if both the browser and server need to agree on the SAME encryption key — without ever sending that key over the network?

**The answer:** Elliptic Curve Diffie-Hellman (ECDH) key agreement.

---

## 2. Why Not Just Use a Static AES Key?

The naive approach would be:

```
❌ BAD APPROACH:
   1. Hardcode an AES key in the JavaScript bundle
   2. Encrypt the photo with that key
   3. Send the ciphertext to the server
   4. Server decrypts with the same hardcoded key
```

**Why this fails completely:**

| Problem | Explanation |
|---------|-------------|
| **Visible in DevTools** | Anyone can open F12 → Sources → find the key in your JS bundle |
| **Visible in network** | Even if you fetch the key from an API, the response is visible in the Network tab |
| **No forward secrecy** | If the key is ever leaked, ALL past and future photos are compromised |
| **Same key for everyone** | Every user encrypts with the same key — one breach exposes all users |
| **Bundle inspection** | `node_modules` or build output can be decompiled to find the key |

**The fundamental problem:** Any key that the browser "knows" can be observed by the user (or an attacker on the same machine). We need a way to **derive** a key that both sides compute independently.

---

## 3. The Core Idea: Diffie-Hellman Key Agreement

Imagine this analogy:

```
THE PAINT-MIXING ANALOGY:

  Public color (known to everyone): YELLOW

  Alice:                                    Bob:
  ┌─────────────────────┐                  ┌─────────────────────┐
  │ Picks SECRET color:  │                  │ Picks SECRET color:  │
  │ RED                  │                  │ BLUE                 │
  │                      │                  │                      │
  │ Mixes: YELLOW + RED  │                  │ Mixes: YELLOW + BLUE │
  │ Gets: ORANGE         │──── sends ──────>│                      │
  │                      │<─── sends ───────│ Gets: GREEN          │
  │                      │                  │                      │
  │ Takes GREEN (Bob's)  │                  │ Takes ORANGE (Alice's)│
  │ Adds own RED secret  │                  │ Adds own BLUE secret │
  │ Gets: BROWN          │                  │ Gets: BROWN          │
  └─────────────────────┘                  └─────────────────────┘

  Both arrive at BROWN — but an eavesdropper who saw YELLOW, ORANGE,
  and GREEN cannot figure out BROWN because they'd need to "un-mix"
  paint, which is computationally infeasible.
```

**In math terms:**
- Alice and Bob agree on a mathematical group (the "curve")
- Each generates a random private number and computes a public point
- They exchange public points
- Each combines the OTHER's public point with their OWN private number
- Both arrive at the same shared secret
- An eavesdropper who sees both public points CANNOT compute the shared secret
  (this is the Elliptic Curve Discrete Logarithm Problem — believed to be computationally infeasible)

---

## 4. Elliptic Curve Primer (P-256)

### What is P-256?

P-256 (also called `secp256r1` or `prime256v1`) is a specific elliptic curve defined by NIST. It's an equation of the form:

```
y² = x³ + ax + b  (mod p)

Where for P-256:
  p = 2²⁵⁶ - 2²²⁴ + 2¹⁹² + 2⁹⁶ - 1   (a 256-bit prime number)
  a = -3
  b = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
```

### Why P-256 specifically?

| Property | Value |
|----------|-------|
| **Key size** | 256 bits (vs RSA's 2048+ bits for equivalent security) |
| **Security level** | ~128-bit symmetric equivalent |
| **Browser support** | Native in Web Crypto API (`crypto.subtle`) |
| **Java support** | Native in JCA (`KeyPairGenerator`, `KeyAgreement`) |
| **Performance** | Key generation + ECDH takes < 1ms on modern hardware |
| **Standard** | NIST FIPS 186-4, widely audited and deployed (TLS 1.3 uses it) |

### Key Pair Anatomy

```
ECDH P-256 Key Pair:
┌──────────────────────────────────────────────────┐
│ PRIVATE KEY                                       │
│ ─────────────                                     │
│ A random 256-bit integer (32 bytes)               │
│ Example: 0x3a7f...b2c1 (just a big number)       │
│ MUST be kept secret — never transmitted           │
│                                                   │
│ PUBLIC KEY                                        │
│ ──────────                                        │
│ A point (x, y) on the P-256 curve                │
│ x = 32 bytes, y = 32 bytes → 64 bytes total      │
│ Computed: PublicKey = PrivateKey × G              │
│   where G is the curve's "generator point"        │
│ SAFE to transmit — cannot reverse to private key  │
└──────────────────────────────────────────────────┘

The × here is "elliptic curve point multiplication" — NOT regular
multiplication. Given PublicKey and G, finding PrivateKey requires
solving the Elliptic Curve Discrete Logarithm Problem (ECDLP),
which has no known efficient algorithm.
```

---

## 5. Full Protocol Sequence — Every Byte Explained

Here is the complete flow, annotated at every step with what's happening at the byte level:

```
┌─────────────────────────────────────────────────────────────────────────┐
│                    COMPLETE PROTOCOL SEQUENCE                           │
│                                                                         │
│  Browser (React)                              Server (Spring Boot)      │
│  ═══════════════                              ════════════════════      │
│                                                                         │
│  ┌──── PHASE 1: SESSION CREATION ────────────────────────────────────┐  │
│  │                                                                    │  │
│  │  Step 1                                                            │  │
│  │  Browser sends:                                                    │  │
│  │  POST /api/crypto/sessions                                        │  │
│  │  (empty body)                     ──────────────────►              │  │
│  │                                                                    │  │
│  │                                          Step 2                    │  │
│  │                                          Server generates:         │  │
│  │                                          ┌───────────────────────┐ │  │
│  │                                          │ serverPrivateKey (32B)│ │  │
│  │                                          │ serverPublicKey (64B) │ │  │
│  │                                          │ sessionId (UUID)      │ │  │
│  │                                          └───────────────────────┘ │  │
│  │                                          Stores in memory:         │  │
│  │                                          sessionId → {             │  │
│  │                                            keyPair,                │  │
│  │                                            createdAt: now(),       │  │
│  │                                            TTL: 5 minutes          │  │
│  │                                          }                         │  │
│  │                                                                    │  │
│  │                                          Step 3                    │  │
│  │                                          Server responds:          │  │
│  │  ◄──────────────────                     {                         │  │
│  │                                            "sessionId": "a1b2-...",│  │
│  │                                            "serverPublicKey": {    │  │
│  │                                              "kty": "EC",          │  │
│  │                                              "crv": "P-256",       │  │
│  │                                              "x": "base64url...",  │  │
│  │                                              "y": "base64url..."   │  │
│  │                                            }                       │  │
│  │                                          }                         │  │
│  └────────────────────────────────────────────────────────────────────┘  │
│                                                                         │
│  ┌──── PHASE 2: CLIENT-SIDE ENCRYPTION ──────────────────────────────┐  │
│  │                                                                    │  │
│  │  Step 4: Generate client ECDH key pair                             │  │
│  │  ┌──────────────────────────────┐                                  │  │
│  │  │ clientPrivateKey (32 bytes)  │                                  │  │
│  │  │ clientPublicKey  (64 bytes)  │                                  │  │
│  │  └──────────────────────────────┘                                  │  │
│  │                                                                    │  │
│  │  Step 5: ECDH Key Agreement                                        │  │
│  │  ┌──────────────────────────────────────────────────────────┐      │  │
│  │  │ sharedSecret = ECDH(clientPrivateKey, serverPublicKey)   │      │  │
│  │  │            = clientPrivateKey × serverPublicKey           │      │  │
│  │  │            = 32 bytes of shared secret material           │      │  │
│  │  └──────────────────────────────────────────────────────────┘      │  │
│  │                                                                    │  │
│  │  Step 6: HKDF Key Derivation                                      │  │
│  │  ┌──────────────────────────────────────────────────────────┐      │  │
│  │  │ aesKey = HKDF-SHA256(                                    │      │  │
│  │  │   IKM:    sharedSecret (32 bytes),                       │      │  │
│  │  │   salt:   sessionId encoded as UTF-8 bytes,              │      │  │
│  │  │   info:   "photo-enc-v1" encoded as UTF-8 bytes,         │      │  │
│  │  │   length: 256 bits (32 bytes)                            │      │  │
│  │  │ )                                                        │      │  │
│  │  │ → 32-byte AES-256 key                                   │      │  │
│  │  └──────────────────────────────────────────────────────────┘      │  │
│  │                                                                    │  │
│  │  Step 7: AES-256-GCM Encryption                                   │  │
│  │  ┌──────────────────────────────────────────────────────────┐      │  │
│  │  │ iv = crypto.getRandomValues(12 bytes)                    │      │  │
│  │  │ ciphertext = AES-GCM-ENCRYPT(                            │      │  │
│  │  │   key:       aesKey,                                     │      │  │
│  │  │   iv:        iv,                                         │      │  │
│  │  │   plaintext: photoBytes                                  │      │  │
│  │  │ )                                                        │      │  │
│  │  │ → ciphertext includes 16-byte GCM authentication tag     │      │  │
│  │  └──────────────────────────────────────────────────────────┘      │  │
│  └────────────────────────────────────────────────────────────────────┘  │
│                                                                         │
│  ┌──── PHASE 3: UPLOAD & SERVER DECRYPTION ──────────────────────────┐  │
│  │                                                                    │  │
│  │  Step 8                                                            │  │
│  │  Browser sends:                                                    │  │
│  │  POST /api/photos                                                  │  │
│  │  Content-Type: multipart/form-data                                 │  │
│  │  ┌─────────────────────────────────┐                               │  │
│  │  │ sessionId: "a1b2-..."           │                               │  │
│  │  │ clientPublicKey: {JWK JSON}     │                               │  │
│  │  │ iv: "base64-encoded-12-bytes"   │ ──────────────────►           │  │
│  │  │ encryptedPhoto: [binary blob]   │                               │  │
│  │  └─────────────────────────────────┘                               │  │
│  │                                                                    │  │
│  │                                          Step 9: Retrieve & Delete │  │
│  │                                          serverKeyPair =           │  │
│  │                                            store.getAndRemove(     │  │
│  │                                              sessionId             │  │
│  │                                            )                       │  │
│  │                                          → KeyPair consumed!       │  │
│  │                                          → Cannot be used again    │  │
│  │                                                                    │  │
│  │                                          Step 10: ECDH (server)    │  │
│  │                                          ┌───────────────────────┐ │  │
│  │                                          │ sharedSecret = ECDH(  │ │  │
│  │                                          │   serverPrivateKey,   │ │  │
│  │                                          │   clientPublicKey     │ │  │
│  │                                          │ )                     │ │  │
│  │                                          │ = SAME 32 bytes as    │ │  │
│  │                                          │   the client computed │ │  │
│  │                                          └───────────────────────┘ │  │
│  │                                                                    │  │
│  │                                          Step 11: HKDF (server)    │  │
│  │                                          ┌───────────────────────┐ │  │
│  │                                          │ aesKey = HKDF-SHA256( │ │  │
│  │                                          │   sharedSecret,       │ │  │
│  │                                          │   salt: sessionId,    │ │  │
│  │                                          │   info: "photo-enc-v1"│ │  │
│  │                                          │   length: 256         │ │  │
│  │                                          │ )                     │ │  │
│  │                                          │ = SAME 32-byte key    │ │  │
│  │                                          └───────────────────────┘ │  │
│  │                                                                    │  │
│  │                                          Step 12: Decrypt          │  │
│  │                                          ┌───────────────────────┐ │  │
│  │                                          │ plainPhoto = AES-GCM- │ │  │
│  │                                          │   DECRYPT(            │ │  │
│  │                                          │     key: aesKey,      │ │  │
│  │                                          │     iv: iv,           │ │  │
│  │                                          │     ciphertext        │ │  │
│  │                                          │   )                   │ │  │
│  │                                          │ → original JPEG bytes │ │  │
│  │                                          └───────────────────────┘ │  │
│  │                                                                    │  │
│  │                                          Step 13: Re-encrypt       │  │
│  │                                          ┌───────────────────────┐ │  │
│  │                                          │ storedData =          │ │  │
│  │                                          │   PhotoEncryptionSvc  │ │  │
│  │                                          │   .encrypt(plainPhoto)│ │  │
│  │                                          │                       │ │  │
│  │                                          │ Format:               │ │  │
│  │                                          │ [1B ver][12B IV]      │ │  │
│  │                                          │ [ciphertext+16B tag]  │ │  │
│  │                                          │                       │ │  │
│  │                                          │ Uses MASTER KEY       │ │  │
│  │                                          │ (not the ECDH key)    │ │  │
│  │                                          └───────────────────────┘ │  │
│  │                                                                    │  │
│  │                                          Step 14: Respond          │  │
│  │  ◄──────────────────                     {                         │  │
│  │                                            "photoId": "f7e3-...", │  │
│  │                                            "status": "encrypted"   │  │
│  │                                          }                         │  │
│  └────────────────────────────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 6. Phase 1: Session Creation

### What happens on the server

```
KeyExchangeController.createSession()
        │
        ▼
KeyExchangeService.generateEcKeyPair()
        │
        │  KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        │  kpg.initialize(new ECGenParameterSpec("secp256r1"));
        │  KeyPair keyPair = kpg.generateKeyPair();
        │
        │  This produces:
        │  ┌──────────────────────────────────────────────┐
        │  │ keyPair.getPrivate()                          │
        │  │   → ECPrivateKey containing:                  │
        │  │     s = random 256-bit integer                │
        │  │     (the "scalar" / secret number)            │
        │  │                                               │
        │  │ keyPair.getPublic()                           │
        │  │   → ECPublicKey containing:                   │
        │  │     W = ECPoint(affineX, affineY)             │
        │  │     each coordinate is a BigInteger (32 bytes)│
        │  │     W = s × G  (point multiplication)         │
        │  └──────────────────────────────────────────────┘
        │
        ▼
SessionKeyStore.store(keyPair)
        │
        │  sessionId = UUID.randomUUID().toString()
        │    → e.g., "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
        │
        │  store.put(sessionId, SessionEntry(keyPair, Instant.now()))
        │    → ConcurrentHashMap for thread safety
        │    → Entry will auto-expire after 5 minutes (TTL)
        │    → Entry will be deleted on first retrieval (single-use)
        │
        ▼
JwkUtil.ecPublicKeyToJwk(publicKey)
        │
        │  Extracts the x and y coordinates from the ECPoint:
        │  ┌──────────────────────────────────────────────┐
        │  │ ECPoint W = publicKey.getW()                  │
        │  │ BigInteger x = W.getAffineX() → 32 bytes     │
        │  │ BigInteger y = W.getAffineY() → 32 bytes     │
        │  │                                               │
        │  │ Encode each as base64url (no padding):        │
        │  │ x → "dGVzdC14LWNvb3JkaW5hdGU..."             │
        │  │ y → "dGVzdC15LWNvb3JkaW5hdGU..."             │
        │  │                                               │
        │  │ Return JWK map:                               │
        │  │ {                                             │
        │  │   "kty": "EC",        ← Key Type: Elliptic   │
        │  │   "crv": "P-256",     ← Curve name           │
        │  │   "x": "base64url",   ← x-coordinate         │
        │  │   "y": "base64url"    ← y-coordinate         │
        │  │ }                                             │
        │  └──────────────────────────────────────────────┘
        │
        ▼
HTTP 200 Response:
{
  "sessionId": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
  "serverPublicKey": {
    "kty": "EC",
    "crv": "P-256",
    "x": "f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU",
    "y": "x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"
  }
}
```

### What the browser receives

The browser now has:
- A `sessionId` (UUID string) — identifies this key exchange session
- The server's public key as a JWK — the (x, y) point on the P-256 curve
- **NOT** the server's private key — that stays in server memory only

---

## 7. Phase 2: Client-Side Encryption

### Step-by-step through `cryptoService.ts`

```
encryptForUpload(serverPublicKeyJwk, sessionId, photoData)
        │
        │  ┌─── Step 4: Generate client key pair ───────────────────┐
        │  │                                                         │
        │  │  crypto.subtle.generateKey(                             │
        │  │    { name: 'ECDH', namedCurve: 'P-256' },              │
        │  │    true,          ← extractable (so we can export       │
        │  │                     the public key as JWK later)        │
        │  │    ['deriveBits']  ← usage: we'll use this for ECDH    │
        │  │  )                                                      │
        │  │                                                         │
        │  │  Result: CryptoKeyPair {                                │
        │  │    publicKey:  CryptoKey (EC P-256, extractable)        │
        │  │    privateKey: CryptoKey (EC P-256, non-extractable*)   │
        │  │  }                                                      │
        │  │                                                         │
        │  │  * The private key is managed by the browser's crypto   │
        │  │    engine. Even JavaScript cannot read its raw bytes.   │
        │  │    It can only be USED for deriveBits, not exported.    │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 5: Import server's public key ─────────────────┐
        │  │                                                         │
        │  │  crypto.subtle.importKey(                               │
        │  │    'jwk',                                               │
        │  │    { kty: "EC", crv: "P-256", x: "...", y: "..." },    │
        │  │    { name: 'ECDH', namedCurve: 'P-256' },              │
        │  │    false,  ← not extractable (we just need to use it)  │
        │  │    []      ← no usages (it's the OTHER side's key)     │
        │  │  )                                                      │
        │  │                                                         │
        │  │  This reconstructs the EC point from base64url x,y     │
        │  │  and wraps it as a CryptoKey object.                   │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 5b: ECDH deriveBits ──────────────────────────┐
        │  │                                                         │
        │  │  crypto.subtle.deriveBits(                              │
        │  │    {                                                    │
        │  │      name: 'ECDH',                                     │
        │  │      public: serverPublicKey   ← server's public key   │
        │  │    },                                                   │
        │  │    clientKeyPair.privateKey,     ← client's private key │
        │  │    256                           ← output: 256 bits     │
        │  │  )                                                      │
        │  │                                                         │
        │  │  INTERNALLY THIS COMPUTES:                              │
        │  │  ──────────────────────────                             │
        │  │  sharedPoint = clientPrivateKey × serverPublicKey       │
        │  │  sharedSecret = sharedPoint.x  (the x-coordinate)      │
        │  │                                                         │
        │  │  Result: ArrayBuffer (32 bytes)                         │
        │  │                                                         │
        │  │  WHY THIS WORKS (the math):                             │
        │  │  ───────────────────────────                            │
        │  │  serverPublicKey  = serverPrivate × G                   │
        │  │  clientPublicKey  = clientPrivate × G                   │
        │  │                                                         │
        │  │  Client computes:                                       │
        │  │    clientPrivate × serverPublicKey                      │
        │  │    = clientPrivate × (serverPrivate × G)                │
        │  │    = (clientPrivate × serverPrivate) × G                │
        │  │                                                         │
        │  │  Server computes:                                       │
        │  │    serverPrivate × clientPublicKey                      │
        │  │    = serverPrivate × (clientPrivate × G)                │
        │  │    = (serverPrivate × clientPrivate) × G                │
        │  │                                                         │
        │  │  Since point multiplication is commutative:             │
        │  │    (a × b) × G  =  (b × a) × G                        │
        │  │                                                         │
        │  │  ∴ Both sides get the SAME point → SAME shared secret  │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 6: HKDF key derivation ───────────────────────┐
        │  │                                                         │
        │  │  // First, import the shared secret as HKDF material   │
        │  │  hkdfKey = crypto.subtle.importKey(                     │
        │  │    'raw', sharedBits, 'HKDF', false, ['deriveKey']     │
        │  │  )                                                      │
        │  │                                                         │
        │  │  // Then derive the actual AES key                     │
        │  │  aesKey = crypto.subtle.deriveKey(                      │
        │  │    {                                                    │
        │  │      name: 'HKDF',                                     │
        │  │      hash: 'SHA-256',                                   │
        │  │      salt: TextEncoder.encode(sessionId),               │
        │  │      info: TextEncoder.encode("photo-enc-v1")           │
        │  │    },                                                   │
        │  │    hkdfKey,                                             │
        │  │    { name: 'AES-GCM', length: 256 },                   │
        │  │    false,    ← non-extractable (good security practice) │
        │  │    ['encrypt']                                          │
        │  │  )                                                      │
        │  │                                                         │
        │  │  Result: CryptoKey (AES-GCM, 256-bit, non-extractable) │
        │  │                                                         │
        │  │  CRITICAL: The parameters must match server EXACTLY:    │
        │  │  ┌────────────┬──────────────────────────────────┐      │
        │  │  │ Parameter  │ Value                            │      │
        │  │  ├────────────┼──────────────────────────────────┤      │
        │  │  │ algorithm  │ HKDF                             │      │
        │  │  │ hash       │ SHA-256                          │      │
        │  │  │ IKM        │ ECDH shared secret (32 bytes)    │      │
        │  │  │ salt       │ sessionId as UTF-8 bytes         │      │
        │  │  │ info       │ "photo-enc-v1" as UTF-8 bytes    │      │
        │  │  │ length     │ 256 bits (32 bytes)              │      │
        │  │  └────────────┴──────────────────────────────────┘      │
        │  │  If ANY of these differ, the keys won't match!          │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 7: AES-256-GCM encryption ────────────────────┐
        │  │                                                         │
        │  │  iv = crypto.getRandomValues(new Uint8Array(12))        │
        │  │    → 12 random bytes (96 bits)                          │
        │  │    → MUST be unique per encryption with the same key    │
        │  │    → 12 bytes is the recommended IV size for GCM        │
        │  │                                                         │
        │  │  ciphertext = crypto.subtle.encrypt(                    │
        │  │    { name: 'AES-GCM', iv: iv },                        │
        │  │    aesKey,                                              │
        │  │    photoBytes     ← the raw JPEG/PNG bytes              │
        │  │  )                                                      │
        │  │                                                         │
        │  │  Result layout:                                         │
        │  │  ┌────────────────────────────────────────────┐         │
        │  │  │ ciphertext body     │ GCM authentication tag│         │
        │  │  │ (same length as     │ (16 bytes / 128 bits) │         │
        │  │  │  plaintext)         │                       │         │
        │  │  └────────────────────────────────────────────┘         │
        │  │                                                         │
        │  │  The auth tag is AUTOMATICALLY appended by Web Crypto.  │
        │  │  It's a MAC (message authentication code) that lets the │
        │  │  decryptor verify the ciphertext hasn't been tampered.  │
        │  └─────────────────────────────────────────────────────────┘
        │
        ▼
Returns: {
  iv: "base64-of-12-bytes",
  ciphertext: Uint8Array[...],
  clientPublicKey: { kty: "EC", crv: "P-256", x: "...", y: "...", ... }
}
```

---

## 8. Phase 3: Server-Side Decryption & Re-Encryption

### The upload request

```
POST /api/photos HTTP/1.1
Content-Type: multipart/form-data; boundary=----WebKitFormBoundary...

------WebKitFormBoundary...
Content-Disposition: form-data; name="sessionId"

a1b2c3d4-e5f6-7890-abcd-ef1234567890
------WebKitFormBoundary...
Content-Disposition: form-data; name="clientPublicKey"

{"kty":"EC","crv":"P-256","x":"...","y":"..."}
------WebKitFormBoundary...
Content-Disposition: form-data; name="iv"

dGVzdGl2MTIzNDU2    (base64 of the 12-byte IV)
------WebKitFormBoundary...
Content-Disposition: form-data; name="encryptedPhoto"; filename="photo.enc"
Content-Type: application/octet-stream

[binary ciphertext bytes]
------WebKitFormBoundary...--
```

### Server-side processing flow

```
PhotoUploadController.uploadPhoto(sessionId, clientPublicKey, iv, encryptedPhoto)
        │
        ▼
PhotoUploadService.processUpload(sessionId, clientPubJwk, iv, ciphertext)
        │
        │  ┌─── Step 9: Retrieve & consume server key pair ────────┐
        │  │                                                         │
        │  │  sessionKeyStore.getAndRemove(sessionId)                │
        │  │                                                         │
        │  │  IMPORTANT: This is an ATOMIC operation.                │
        │  │  ConcurrentHashMap.remove() is thread-safe.             │
        │  │                                                         │
        │  │  After this call:                                       │
        │  │  - The key pair is GONE from the store                  │
        │  │  - No second request can use this session               │
        │  │  - This prevents REPLAY ATTACKS                         │
        │  │                                                         │
        │  │  If sessionId not found or expired → CryptoException    │
        │  │  (returns HTTP 400 to client)                           │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 10: Reconstruct client public key ────────────┐
        │  │                                                         │
        │  │  JwkUtil.jwkToEcPublicKey(clientPubJwk)                 │
        │  │                                                         │
        │  │  1. Decode base64url x → byte[32]                      │
        │  │  2. Decode base64url y → byte[32]                      │
        │  │  3. Create ECPoint(BigInteger(1,x), BigInteger(1,y))   │
        │  │     (the "1" means treat bytes as positive/unsigned)    │
        │  │  4. Build ECPublicKeySpec with P-256 curve params       │
        │  │  5. KeyFactory.getInstance("EC").generatePublic(spec)   │
        │  │     → ECPublicKey object                                │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 10-11: ECDH + HKDF (server side) ────────────┐
        │  │                                                         │
        │  │  keyExchangeService.deriveSharedKey(                    │
        │  │    serverPrivateKey, clientPublicKey, sessionId          │
        │  │  )                                                      │
        │  │                                                         │
        │  │  Internally:                                            │
        │  │  ┌──────────────────────────────────────────────┐       │
        │  │  │ KeyAgreement ka = KeyAgreement.getInstance(  │       │
        │  │  │   "ECDH"                                     │       │
        │  │  │ );                                           │       │
        │  │  │ ka.init(serverPrivateKey);                   │       │
        │  │  │ ka.doPhase(clientPublicKey, true);           │       │
        │  │  │ byte[] sharedSecret = ka.generateSecret();   │       │
        │  │  │   → SAME 32 bytes the client computed!       │       │
        │  │  │                                              │       │
        │  │  │ byte[] aesKey = hkdfSha256(                  │       │
        │  │  │   ikm:  sharedSecret,                        │       │
        │  │  │   salt: sessionId.getBytes(UTF_8),           │       │
        │  │  │   info: "photo-enc-v1".getBytes(UTF_8),      │       │
        │  │  │   length: 32                                 │       │
        │  │  │ );                                           │       │
        │  │  │   → SAME 32-byte AES key the client derived! │       │
        │  │  └──────────────────────────────────────────────┘       │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 12: Decrypt with ECDH-derived key ────────────┐
        │  │                                                         │
        │  │  keyExchangeService.decryptClientPhoto(                  │
        │  │    derivedKey, iv, ciphertext                            │
        │  │  )                                                      │
        │  │                                                         │
        │  │  Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding")│
        │  │  cipher.init(DECRYPT_MODE, aesKeySpec, GCMParams(iv))   │
        │  │  byte[] plainPhoto = cipher.doFinal(ciphertext)         │
        │  │                                                         │
        │  │  GCM automatically verifies the 16-byte auth tag.       │
        │  │  If ANY byte of the ciphertext was altered in transit,  │
        │  │  doFinal() throws AEADBadTagException → CryptoException │
        │  │  → HTTP 400 "data may be tampered"                      │
        │  │                                                         │
        │  │  If successful: plainPhoto = original JPEG bytes!       │
        │  └─────────────────────────────────────────────────────────┘
        │
        │  ┌─── Step 13: Re-encrypt with master key ───────────────┐
        │  │                                                         │
        │  │  photoEncryptionService.encrypt(plainPhoto)             │
        │  │                                                         │
        │  │  This uses the EXISTING service (untouched by us):      │
        │  │  - Generates a fresh random 12-byte IV                  │
        │  │  - Encrypts with the server's MASTER AES-256 key       │
        │  │  - Produces: [1B version][12B IV][ciphertext+16B tag]   │
        │  │                                                         │
        │  │  WHY RE-ENCRYPT?                                        │
        │  │  ─────────────                                          │
        │  │  The ECDH-derived key was EPHEMERAL — it existed only   │
        │  │  for this one session. Once the session is consumed,    │
        │  │  that key can never be reconstructed.                   │
        │  │                                                         │
        │  │  For STORAGE, we need a key that persists — the master  │
        │  │  key. This key is:                                      │
        │  │  - Loaded from config/environment variables             │
        │  │  - Same across server restarts                          │
        │  │  - Managed by the ops team (HSM, Vault, etc.)          │
        │  │                                                         │
        │  │  This gives us TWO layers:                              │
        │  │  - Transport encryption: ECDH (forward secrecy)         │
        │  │  - At-rest encryption: Master key (durable)             │
        │  └─────────────────────────────────────────────────────────┘
        │
        ▼
Returns: { "photoId": "f7e3...", "status": "encrypted" }
```

---

## 9. HKDF: Why Raw ECDH Output Isn't Enough

### The problem with raw ECDH output

```
RAW ECDH OUTPUT (the x-coordinate of the shared point):

  ┌────────────────────────────────────────────────────┐
  │ Looks like:  0x7a3f...2b1c  (32 bytes)            │
  │                                                     │
  │ Problems:                                           │
  │ 1. NOT uniformly random — it's a point coordinate  │
  │    on a curve, so some bit patterns are impossible  │
  │ 2. Correlated with the public keys — an attacker   │
  │    with partial info could narrow down possibilities│
  │ 3. No domain separation — if you use the same key  │
  │    pair for two different protocols, they'd derive  │
  │    the same secret                                  │
  └────────────────────────────────────────────────────┘

AFTER HKDF (the derived key):

  ┌────────────────────────────────────────────────────┐
  │ Looks like:  0xe1f5...9c3d  (32 bytes)            │
  │                                                     │
  │ Properties:                                         │
  │ 1. Computationally indistinguishable from random    │
  │ 2. No correlation with public keys                  │
  │ 3. Different salt → different key (domain separated)│
  │ 4. Different info → different key (protocol binding)│
  └────────────────────────────────────────────────────┘
```

### HKDF internals (RFC 5869)

HKDF has two phases:

```
PHASE 1: EXTRACT
════════════════
Purpose: Concentrate entropy from a non-uniform input into a
         fixed-length pseudorandom key (PRK)

  PRK = HMAC-SHA256(key=salt, data=IKM)

  In our case:
    salt = sessionId bytes (e.g., "a1b2c3d4-..." → ~36 bytes)
    IKM  = ECDH shared secret (32 bytes)
    PRK  = 32 bytes of pseudorandom material

  Why salt matters:
  - Same ECDH output + different sessionId → different PRK
  - This is DOMAIN SEPARATION — each session gets unique keying material
  - Even if two sessions accidentally produced the same ECDH output
    (astronomically unlikely), the keys would still differ


PHASE 2: EXPAND
═══════════════
Purpose: Expand the PRK into the desired amount of output key material

  T(0) = empty string
  T(1) = HMAC-SHA256(key=PRK, data=T(0) || info || 0x01)
  T(2) = HMAC-SHA256(key=PRK, data=T(1) || info || 0x02)
  ...
  OKM  = T(1) || T(2) || ... (truncated to desired length)

  In our case:
    info   = "photo-enc-v1" bytes (protocol identifier)
    length = 32 bytes (for AES-256)
    → Only T(1) is needed (32 bytes from one HMAC)

  Why info matters:
  - "photo-enc-v1" binds the key to THIS specific protocol
  - If we later add "photo-enc-v2" with different encryption params,
    it would derive a completely different key from the same ECDH output
  - Prevents cross-protocol attacks


COMPLETE PICTURE:

  ECDH output ──► EXTRACT(salt=sessionId) ──► PRK ──► EXPAND(info="photo-enc-v1") ──► AES key
  (non-uniform)   (concentrate entropy)      (PRK)    (stretch to desired length)     (uniform)
```

---

## 10. AES-256-GCM: Authenticated Encryption

### Why GCM (not CBC, CTR, etc.)?

```
AES MODE COMPARISON:
────────────────────

  AES-CBC (Cipher Block Chaining):
  ┌────────────────────────────────────────────────────┐
  │ ✓ Confidentiality (hides plaintext)                │
  │ ✗ NO integrity (attacker can flip ciphertext bits  │
  │   and produce valid-looking but corrupted output)  │
  │ ✗ Requires separate HMAC for integrity             │
  │ ✗ Padding oracle attacks (historically devastating)│
  └────────────────────────────────────────────────────┘

  AES-CTR (Counter mode):
  ┌────────────────────────────────────────────────────┐
  │ ✓ Confidentiality                                  │
  │ ✓ No padding needed (stream cipher mode)           │
  │ ✗ NO integrity (same problem as CBC)               │
  │ ✗ Catastrophic if counter/nonce reused             │
  └────────────────────────────────────────────────────┘

  AES-GCM (Galois/Counter Mode):                        ◄── WE USE THIS
  ┌────────────────────────────────────────────────────┐
  │ ✓ Confidentiality (AES-CTR internally)             │
  │ ✓ Integrity (built-in GHASH authentication)        │
  │ ✓ Authentication tag detects ANY tampering          │
  │ ✓ No padding needed                                │
  │ ✓ Parallelizable (fast on modern CPUs)             │
  │ ✓ Single-pass (encrypt + authenticate together)    │
  │ ✓ Standard in TLS 1.3, SSH, IPsec                  │
  │                                                     │
  │ ⚠ MUST NOT reuse (key, IV) pair — our ephemeral    │
  │   keys + random IVs make this effectively impossible│
  └────────────────────────────────────────────────────┘
```

### GCM encryption internals

```
INPUT:
  key       = 32 bytes (AES-256)
  iv/nonce  = 12 bytes (96 bits, randomly generated)
  plaintext = N bytes (the photo)
  aad       = 0 bytes (we don't use Additional Authenticated Data)

PROCESS:
  ┌──────────────────────────────────────────────────────────────┐
  │                                                              │
  │  1. AES-CTR encryption:                                      │
  │     counter₀ = iv || 0x00000001                              │
  │     counter₁ = iv || 0x00000002                              │
  │     ...                                                      │
  │     For each 16-byte block of plaintext:                     │
  │       cipherBlock[i] = plainBlock[i] ⊕ AES(key, counter[i]) │
  │                                                              │
  │  2. GHASH authentication:                                    │
  │     H = AES(key, 0¹²⁸)   ← hash subkey                     │
  │     Compute a polynomial hash (in GF(2¹²⁸)) over:           │
  │       - AAD blocks (empty in our case)                       │
  │       - Ciphertext blocks                                    │
  │       - Length block (len(AAD) || len(ciphertext))            │
  │     Result: GHASH output (16 bytes)                          │
  │                                                              │
  │  3. Authentication tag:                                      │
  │     tag = GHASH_output ⊕ AES(key, counter₀)                 │
  │     → 16 bytes (128 bits)                                    │
  │                                                              │
  └──────────────────────────────────────────────────────────────┘

OUTPUT:
  ┌──────────────────────────────────┬──────────────────┐
  │ ciphertext (same size as input)  │ auth tag (16B)   │
  └──────────────────────────────────┴──────────────────┘

  Web Crypto and Java both append the tag to the ciphertext.
  Total output size = plaintext.length + 16 bytes.


DECRYPTION:
  1. Separate ciphertext and tag (last 16 bytes)
  2. Recompute GHASH over the ciphertext
  3. Recompute expected tag
  4. CONSTANT-TIME compare with received tag
     - If mismatch → throw exception (tampered!)
     - If match → proceed to decrypt via AES-CTR
  5. Return plaintext
```

---

## 11. JWK Format: How Public Keys Travel as JSON

### JWK structure for EC P-256

```json
{
  "kty": "EC",
  "crv": "P-256",
  "x": "f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU",
  "y": "x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"
}
```

### Field-by-field explanation

```
┌──────────────────────────────────────────────────────────────────┐
│ "kty": "EC"                                                      │
│  Key Type. "EC" = Elliptic Curve.                                │
│  Other types: "RSA", "oct" (symmetric), "OKP" (Ed25519/X25519)  │
│                                                                   │
│ "crv": "P-256"                                                   │
│  Curve name. Tells the recipient which curve parameters to use.  │
│  "P-256" = NIST P-256 = secp256r1 = prime256v1                  │
│  (all the same curve, different naming conventions)              │
│                                                                   │
│ "x": "f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU"             │
│  The x-coordinate of the EC point, base64url-encoded (no padding)│
│  Decoded: 32 bytes → BigInteger → the x value on the curve      │
│                                                                   │
│  base64url differs from standard base64:                         │
│    '+' → '-'                                                     │
│    '/' → '_'                                                     │
│    No '=' padding                                                │
│                                                                   │
│ "y": "x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"             │
│  The y-coordinate, same encoding.                                │
│  Together (x, y) fully define the public key point on the curve. │
└──────────────────────────────────────────────────────────────────┘

BYTE-LEVEL EXAMPLE:

  EC Public Key Point: (x, y) where x and y are 256-bit integers

  x as BigInteger: 89198137348484...  (a huge number)
  x as bytes:      [0x7f, 0xcd, 0xce, 0x27, 0x70, 0xf6, 0xc4, ...]  (32 bytes)
  x as base64url:  "f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU"

  CONVERSION IN JAVA (JwkUtil.java):
  ───────────────────────────────────
  ECPoint point = publicKey.getW();
  BigInteger xInt = point.getAffineX();   // huge integer
  byte[] xBytes = toFixedLength(xInt, 32); // pad/trim to exactly 32 bytes
  String xB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(xBytes);

  CONVERSION IN BROWSER (Web Crypto):
  ────────────────────────────────────
  const jwk = await crypto.subtle.exportKey('jwk', publicKey);
  // jwk.x and jwk.y are already base64url strings — Web Crypto handles it

  REVERSE (JWK → ECPublicKey in Java):
  ─────────────────────────────────────
  byte[] xBytes = Base64.getUrlDecoder().decode(jwk.get("x"));
  BigInteger xInt = new BigInteger(1, xBytes);  // "1" = positive sign
  // ... same for y ...
  ECPoint point = new ECPoint(xInt, yInt);
  // Build ECPublicKeySpec with P-256 params → KeyFactory → ECPublicKey
```

---

## 12. Security Properties & Attack Resistance

### What this protocol defends against

```
┌─────────────────────────────────────────────────────────────────────────┐
│ ATTACK                      │ DEFENSE                                   │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Network eavesdropping       │ ECDH: shared secret never sent over wire  │
│ (passive MITM)              │ Only public keys are transmitted           │
│                             │ Attacker sees: pubKeyA, pubKeyB, ciphertext│
│                             │ Cannot compute: sharedSecret or AES key   │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Replay attacks              │ Single-use sessions: getAndRemove()       │
│ (resending captured request)│ After first use, session key is deleted   │
│                             │ Second upload with same sessionId → 400   │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Ciphertext tampering        │ AES-GCM authentication tag                │
│ (bit-flipping attack)       │ ANY modification to ciphertext →          │
│                             │ tag verification fails → decryption error │
│                             │ Attacker cannot modify photo undetected   │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Session hijacking           │ 5-minute TTL on sessions                  │
│ (using an old session)      │ Expired sessions auto-purged              │
│                             │ Scheduled cleanup every 60 seconds        │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Resource exhaustion          │ maxActive session cap (default: 1000)     │
│ (creating millions of       │ Beyond limit → IllegalStateException      │
│  sessions to exhaust memory)│ → HTTP 429 Too Many Requests              │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Cross-session key confusion │ HKDF salt = sessionId                     │
│                             │ Different sessionId → different AES key    │
│                             │ Even with same ECDH output (impossible    │
│                             │ in practice), keys would still differ     │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Forward secrecy             │ Ephemeral key pairs (both sides)          │
│ (compromise future keys     │ Each session uses fresh ECDH keys         │
│  → decrypt past traffic)    │ Compromising one session's keys reveals   │
│                             │ NOTHING about other sessions              │
│                             │                                           │
├─────────────────────────────┼───────────────────────────────────────────┤
│                             │                                           │
│ Key extraction from JS      │ Web Crypto non-extractable keys           │
│ (DevTools inspection)       │ The AES key is a CryptoKey object —      │
│                             │ JS cannot read its raw bytes              │
│                             │ crypto.subtle.exportKey() would throw     │
│                             │                                           │
└─────────────────────────────┴───────────────────────────────────────────┘
```

### What this protocol does NOT defend against

```
⚠ LIMITATIONS:

1. Active MITM (no certificate pinning)
   If an attacker can intercept AND modify traffic (not just observe),
   they could substitute their own public key. This requires HTTPS +
   proper certificate validation to prevent. Our protocol assumes
   HTTPS is the transport layer.

2. Compromised browser
   If the user's machine has malware, it can read the photo BEFORE
   encryption. No client-side encryption can defend against a
   compromised client.

3. Compromised server
   The server sees the plaintext photo (briefly) after ECDH decryption
   and before re-encryption. A compromised server could exfiltrate it.
   True E2E encryption (where the server NEVER sees plaintext) would
   require the recipient to have their own key pair.

4. Denial of service
   While we cap max sessions, an attacker could still flood the
   /api/crypto/sessions endpoint. Rate limiting (not implemented)
   would be needed for production.
```

---

## 13. Code Walkthrough — Following the Bytes

### A concrete example with real(ish) values

```
═══════════════════════════════════════════════════════════════════
STEP-BY-STEP WITH SAMPLE VALUES
═══════════════════════════════════════════════════════════════════

1. SERVER GENERATES KEY PAIR
   serverPrivate = 0x3a7f8b2c...  (32 bytes, kept secret)
   serverPublic  = (
     x: 0x7fcdc e27 70f6 c45d 4183 cbee 6fdb 4b7b 5807 3335 7be9 ef13 bacf 6e3c 7bd1 5445
     y: 0xc7f1 44cd 1bbd 9b7e 872c dfed b9ee b9f4 b369 5d6e a90b 24ad 8a46 2328 858e e5ad
   )
   sessionId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"

2. CLIENT GENERATES KEY PAIR
   clientPrivate = 0x5e91a0d3...  (32 bytes, kept secret)
   clientPublic  = (
     x: 0x2b7e 1516 28ae d2a6 abf7 1588 09cf 4f3c ...
     y: 0x6bc1 bee2 2e40 9f96 e93d 7e11 7393 172a ...
   )

3. ECDH (CLIENT SIDE)
   sharedPoint = clientPrivate × serverPublic
   sharedSecret = sharedPoint.x = 0x9f4a...7c2e  (32 bytes)

4. ECDH (SERVER SIDE — same result!)
   sharedPoint = serverPrivate × clientPublic
   sharedSecret = sharedPoint.x = 0x9f4a...7c2e  (SAME 32 bytes!)

5. HKDF EXTRACT
   salt = UTF-8("a1b2c3d4-e5f6-7890-abcd-ef1234567890") = 36 bytes
   PRK  = HMAC-SHA256(key=salt, data=sharedSecret) = 32 bytes
   PRK  = 0xb4e1...3f8a

6. HKDF EXPAND
   info = UTF-8("photo-enc-v1") = 12 bytes
   T(1) = HMAC-SHA256(key=PRK, data="" || info || 0x01)
   aesKey = T(1)[0..31] = 0xd7c2...e5f1  (32 bytes = AES-256 key)

   Both client and server now hold: 0xd7c2...e5f1

7. CLIENT ENCRYPTS
   photo = [0xFF, 0xD8, 0xFF, 0xE0, ...]  (JPEG bytes, say 50,000 bytes)
   iv    = [0x1a, 0x2b, 0x3c, 0x4d, 0x5e, 0x6f, 0x7a, 0x8b, 0x9c, 0xad, 0xbe, 0xcf]
   ciphertext = AES-GCM-ENC(key=aesKey, iv=iv, plaintext=photo)
              = [encrypted bytes...] + [16-byte auth tag]
              = 50,016 bytes total

8. UPLOAD (multipart/form-data)
   sessionId:       "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
   clientPublicKey: {"kty":"EC","crv":"P-256","x":"...","y":"..."}
   iv:              "GisbPE1eb3p4i5ytvs8=" (base64 of 12 bytes)
   encryptedPhoto:  [50,016 bytes of binary]

9. SERVER DECRYPTS
   Retrieves serverKeyPair by sessionId (and DELETES it)
   Recomputes ECDH → HKDF → same aesKey
   AES-GCM-DEC(key=aesKey, iv=iv, ciphertext) → original JPEG bytes

10. SERVER RE-ENCRYPTS
    newIv = [random 12 bytes]
    stored = [0x01] + [newIv] + AES-GCM-ENC(key=masterKey, iv=newIv, photo)
    (using the master key from application.yml)
```

---

## 14. What Could Go Wrong (Common Pitfalls)

### Pitfall 1: HKDF parameter mismatch

```
❌ WRONG: Client uses salt="session123", server uses salt="SESSION123"
   → Different keys derived → Server cannot decrypt → GCM tag fails

❌ WRONG: Client uses info="photo-enc-v1", server uses info="photo_enc_v1"
   → Same problem — a single byte difference produces a completely different key

✅ FIX: Define constants in one place, use exact same encoding (UTF-8)
   Our code: HKDF_INFO = "photo-enc-v1" on both sides
```

### Pitfall 2: BigInteger leading zeros

```
❌ WRONG: Encoding a P-256 coordinate as BigInteger.toByteArray()
   BigInteger might produce 31 bytes (if high bit is 0) or 33 bytes
   (if high bit is 1, it adds a 0x00 sign byte)

   Example:
   x = 0x00a1b2c3... → toByteArray() = [0x00, 0xa1, 0xb2, ...] (33 bytes!)
   x = 0x7fb2c3...   → toByteArray() = [0x7f, 0xb2, ...]       (32 bytes OK)
   x = 0x007fb2...    → toByteArray() = [0x7f, 0xb2, ...]       (31 bytes!)

✅ FIX: toFixedLength() pads or trims to exactly 32 bytes
   This is what JwkUtil.toFixedLength() does:
   - If >32 bytes: strip leading byte(s) (sign padding)
   - If <32 bytes: pad with leading zeros
```

### Pitfall 3: IV reuse

```
❌ CATASTROPHIC: Using the same (key, IV) pair twice with AES-GCM
   → Leaks plaintext via XOR of two ciphertexts
   → Authentication becomes completely broken (GHASH key recovery)

   This is THE most dangerous mistake with GCM.

✅ WHY WE'RE SAFE:
   - Each session uses a DIFFERENT ECDH key pair → different AES key
   - Each encryption uses crypto.getRandomValues(12) → random IV
   - Since each session has a unique key, even an IV collision is harmless
   - (For the same key, random 96-bit IVs give ~2³² encryptions before
     birthday collision becomes probable — and we only encrypt ONCE per key)
```

### Pitfall 4: Forgetting single-use enforcement

```
❌ DANGEROUS: Allowing a sessionId to be used multiple times
   → Replay attack: attacker captures the upload request and re-sends it
   → Server re-processes the same encrypted photo

✅ FIX: getAndRemove() atomically retrieves AND deletes the session
   ConcurrentHashMap.remove() is thread-safe — even concurrent requests
   can't both succeed. Only the first caller gets the key pair.
```

---

## 15. Glossary

| Term | Definition |
|------|-----------|
| **ECDH** | Elliptic Curve Diffie-Hellman. A key agreement protocol where two parties each generate EC key pairs and combine their private key with the other's public key to derive a shared secret. |
| **P-256** | A specific NIST-defined elliptic curve (also called `secp256r1`). Uses a 256-bit prime field. Provides ~128-bit security. |
| **HKDF** | HMAC-based Key Derivation Function (RFC 5869). Extracts entropy from a non-uniform input and expands it into cryptographically strong key material. |
| **AES-256-GCM** | Advanced Encryption Standard with 256-bit keys in Galois/Counter Mode. Provides both confidentiality (encryption) and integrity (authentication tag). |
| **IV / Nonce** | Initialization Vector. A unique value used with each encryption operation to ensure the same plaintext encrypts to different ciphertext. For GCM, 12 bytes is recommended. |
| **GCM Auth Tag** | A 16-byte (128-bit) authentication tag produced by GCM. Detects any tampering with the ciphertext. |
| **JWK** | JSON Web Key (RFC 7517). A JSON format for representing cryptographic keys. For EC keys, includes key type, curve name, and base64url-encoded coordinates. |
| **Base64url** | A URL-safe variant of Base64 encoding. Uses `-` instead of `+` and `_` instead of `/`, with no `=` padding. |
| **Forward Secrecy** | The property that compromising long-term keys doesn't compromise past session keys. Achieved by using ephemeral (per-session) key pairs. |
| **Ephemeral Key** | A key pair generated for a single session and discarded after use. Both client and server generate ephemeral ECDH keys. |
| **Master Key** | A long-lived symmetric key used for at-rest encryption. Stored in server configuration, not derived per-session. |
| **Salt** | A non-secret value used in key derivation to ensure different outputs from the same input. We use `sessionId` as the HKDF salt. |
| **Info** | A context string in HKDF that binds the derived key to a specific protocol or purpose. We use `"photo-enc-v1"`. |
| **IKM** | Input Keying Material. The raw secret input to HKDF — in our case, the ECDH shared secret. |
| **PRK** | Pseudorandom Key. The intermediate output of HKDF's extract phase. |
| **OKM** | Output Keying Material. The final derived key from HKDF's expand phase. |
| **GHASH** | The polynomial hash function used in GCM mode for authentication. Operates in the Galois field GF(2¹²⁸). |
| **KeyAgreement** | Java's `javax.crypto.KeyAgreement` class that performs ECDH. `init()` with our private key, `doPhase()` with their public key, `generateSecret()` to get the shared secret. |
| **deriveBits** | Web Crypto API method that performs the raw ECDH computation, returning the shared secret as an ArrayBuffer. |
| **deriveKey** | Web Crypto API method that performs HKDF and directly produces a CryptoKey (non-extractable by default). |
| **ConcurrentHashMap** | Java's thread-safe hash map. `remove()` is atomic — in a race condition, only one thread gets the value. |
| **TTL** | Time To Live. Sessions expire after 5 minutes (configurable). Prevents stale sessions from accumulating. |

---

*This document describes the implementation at `/Users/sam/temp/empty/null/20260217_a451fd0b/`.*
*Backend: Spring Boot 3.4.3 (Java 17) — Frontend: React 19 + Vite + TypeScript.*
