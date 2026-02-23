# End-to-End Encryption: ECDH + HKDF + AES-GCM

## Overview

This document describes how to implement end-to-end encryption (E2EE) between a frontend (browser) and backend using ECDH for key exchange, HKDF for key derivation, and AES-GCM for authenticated encryption.

---

## 1. ECDH P-256 Key Exchange

### What is ECDH?

Elliptic Curve Diffie-Hellman (ECDH) is a key exchange protocol that allows two parties to generate a shared secret without ever transmitting the private keys.

### How It Works

| Party | Has |
|-------|-----|
| Client | `privA` (random), `pubA = privA × G` |
| Server | `privB` (random), `pubB = privB × G` |

Both parties know `G` (the generator point for P-256, standardized and hardcoded in Web Crypto).

**Shared Secret:**
```
Client: ECDH = privA × pubB
Server: ECDH = privB × pubA
Result: Same secret!
```

### Why P-256?

- **Forward secrecy**: Each session uses fresh ephemeral keys
- **Smaller keys**: ~32 bytes vs RSA 2048-bit at ~256 bytes
- **Web Crypto support**: Natively supported in browsers

---

## 2. HKDF (Key Derivation)

### Why HKDF?

Raw ECDH output is:
- **Not uniformly random** — has mathematical patterns
- **Deterministic** — same inputs = same output

HKDF converts raw ECDH output into properly distributed encryption keys.

### HKDF Stages

```
ECDH shared secret (32 bytes)
         │
         ▼
┌────────────────────────┐
│ HKDF-Extract           │
│ Input: secret + salt   │
│ Output: PRK (32 bytes) │
└────────────────────────┘
         │
         ▼
┌────────────────────────┐
│ HKDF-Expand            │
│ Input: PRK + info      │
│ Output: AES key        │
└────────────────────────┘
```

| Term | Meaning |
|------|---------|
| **Salt** | Random data (16 bytes) to make each derived key unique |
| **Info** | Context string (e.g., "encryption-key") to bind key to purpose |
| **PRK** | Pseudo-Random Key after extraction |

---

## 3. AES-GCM Encryption

### What is AES-GCM?

AES-GCM is an authenticated encryption mode that provides:
- **Confidentiality** (encryption)
- **Integrity** (tamper detection)
- **Authentication** (proof sender has the key)

### Components

| Component | Size | Secret? | Purpose |
|-----------|------|---------|---------|
| **Salt** | 16 bytes | No | Key diversification |
| **IV** | 12 bytes | No | Encryption uniqueness |
| **AuthTag** | 16 bytes | No | Tamper detection |

### Why Both Salt and IV?

- **Salt** → unique key (HKDF layer)
- **IV** → unique encryption (AES-GCM layer)

They protect at different cryptographic levels — both needed.

---

## 4. Full Encryption Flow

### Client Side (Encrypt Photo)

```javascript
async function encryptPhoto(photoFile, serverPublicKeyJwk) {
  // 1. Generate ephemeral keypair
  const clientKeyPair = await crypto.subtle.generateKey(
    { name: 'ECDH', namedCurve: 'P-256' },
    true, ['deriveBits']
  );

  // 2. Import server's static public key
  const serverPubKey = await crypto.subtle.importKey(
    'jwk', serverPublicKeyJwk,
    { name: 'ECDH', namedCurve: 'P-256' }, true, []
  );

  // 3. Derive shared secret (32 bytes)
  const sharedSecret = await crypto.subtle.deriveBits(
    { name: 'ECDH', public: serverPubKey },
    clientKeyPair.privateKey, 256
  );

  // 4. HKDF: Convert shared secret → AES key
  const salt = crypto.getRandomValues(new Uint8Array(16));
  const aesKey = await crypto.subtle.deriveKey(
    {
      name: 'HKDF',
      salt: salt,
      info: new TextEncoder().encode('photo-encryption-v1'),
      hash: 'SHA-256'
    },
    await crypto.subtle.importKey(
      'raw', sharedSecret, { name: 'HKDF' }, false, ['deriveKey']
    ),
    { name: 'AES-GCM', length: 256 },
    false, ['encrypt']
  );

  // 5. Encrypt with AES-GCM
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encryptedPhoto = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: iv },
    aesKey,
    await photoFile.arrayBuffer()
  );

  // 6. Export client's public key to send
  const clientPubKeyJwk = await crypto.subtle.exportKey(
    'jwk', clientKeyPair.publicKey
  );

  return {
    clientPublicKey: clientPubKeyJwk,
    salt: Array.from(salt),
    iv: Array.from(iv),
    encryptedPhoto: Array.from(new Uint8Array(encryptedPhoto))
  };
}
```

### Server Side (Decrypt Photo)

```javascript
async function decryptPhoto(payload, serverPrivateKey) {
  // 1. Import client's public key
  const clientPubKey = await crypto.subtle.importKey(
    'jwk', payload.clientPublicKey,
    { name: 'ECDH', namedCurve: 'P-256' }, true, []
  );

  // 2. Recompute shared secret
  const sharedSecret = await crypto.subtle.deriveBits(
    { name: 'ECDH', public: clientPubKey },
    serverPrivateKey,
    256
  );

  // 3. Derive same AES key
  const aesKey = await crypto.subtle.deriveKey(
    {
      name: 'HKDF',
      salt: new Uint8Array(payload.salt),
      info: new TextEncoder().encode('photo-encryption-v1'),
      hash: 'SHA-256'
    },
    await crypto.subtle.importKey(
      'raw', sharedSecret, { name: 'HKDF' }, false, ['deriveKey']
    ),
    { name: 'AES-GCM', length: 256 },
    false, ['decrypt']
  );

  // 4. Decrypt photo
  const decryptedPhoto = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: new Uint8Array(payload.iv) },
    aesKey,
    new Uint8Array(payload.encryptedPhoto)
  );

  return new Blob([decryptedPhoto]);
}
```

---

## 5. What Gets Sent Over Network

| Field | Type | Secret? | Purpose |
|-------|------|---------|---------|
| `clientPublicKey` | JWK | No | For server to derive shared secret |
| `salt` | Array | No | HKDF salt |
| `iv` | Array | No | AES-GCM nonce |
| `encryptedPhoto` | Array | No | Encrypted data |

---

## 6. Security Summary

| Property | How Achieved |
|----------|--------------|
| **Forward Secrecy** | Client uses ephemeral keypair per session |
| **Key Uniqueness** | Salt ensures different AES key per message |
| **Encryption Uniqueness** | IV ensures different ciphertext per message |
| **Tamper Detection** | AuthTag verifies integrity |
| **No Key Transmission** | Only public keys exchanged |

---

## 7. Server Key Setup (One-Time)

```javascript
// Generate static keypair (store private key securely!)
const serverKeyPair = await crypto.subtle.generateKey(
  { name: 'ECDH', namedCurve: 'P-256' },
  true,
  ['deriveBits', 'deriveKey']
);

// Export public key to embed in frontend
const serverPublicKeyJwk = await crypto.subtle.exportKey(
  'jwk', 
  serverKeyPair.publicKey
);

// Store this in frontend:
// { kty: "EC", crv: "P-256", x: "...", y: "..." }
```

---

## 8. Glossary

| Term | Definition |
|------|------------|
| **ECDH** | Elliptic Curve Diffie-Hellman — key exchange protocol |
| **P-256** | Standard elliptic curve (nistP-256) |
| **G** | Generator point on P-256 curve (standardized, known to all) |
| **HKDF** | HMAC-based Key Derivation Function (RFC 5869) |
| **Salt** | Random data for key derivation |
| **IV** | Initialization Vector for AES-GCM |
| **AuthTag** | Authentication tag for tamper detection |
| **AEAD** | Authenticated Encryption with Associated Data |
| **E2EE** | End-to-End Encryption |
