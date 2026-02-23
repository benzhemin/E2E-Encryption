# 08 — Security Analysis

Threat model, attack resistance, forward secrecy, and common pitfalls.

---

## 8.1 Threat Model

### What We Protect Against

| Threat Actor | Capability | In Scope? |
|-------------|-----------|-----------|
| Passive network observer | Can read all traffic (packet capture) | Yes |
| Replay attacker | Can resend captured requests | Yes |
| Ciphertext tamperer | Can modify bytes in transit | Yes |
| Session guesser | Can attempt to guess valid session IDs | Yes |
| Resource exhaustion attacker | Can flood session creation endpoint | Partially (capped) |
| Compromised browser | Has full access to user's machine | No |
| Active MITM | Can intercept AND modify traffic in real-time | No (requires HTTPS) |
| Compromised server | Has access to server memory | No |

### Trust Boundaries

```
┌─────────────────────────────────┐
│ TRUSTED                         │
│ - Browser's Web Crypto engine   │
│ - Java's JCA providers          │
│ - The P-256 curve math          │
│ - OS CSPRNG (SecureRandom)      │
│ - HTTPS transport (assumed)     │
└─────────────────────────────────┘

┌─────────────────────────────────┐
│ UNTRUSTED                       │
│ - Network between browser and   │
│   server (why we encrypt)       │
│ - JavaScript bundle (why keys   │
│   are non-extractable)          │
│ - Any data from the client      │
│   (validated before use)        │
└─────────────────────────────────┘
```

---

## 8.2 Attack-by-Attack Analysis

### Attack: Passive Eavesdropping

```
Attacker captures:
  1. POST /api/crypto/sessions response:
     → sessionId, serverPublicKey (x, y)
  2. POST /api/photos request:
     → sessionId, clientPublicKey, iv, encryptedPhoto

Can the attacker decrypt the photo?

  They have: serverPublicKey, clientPublicKey
  They need: ECDH shared secret = serverPrivate × clientPublic
                                 = clientPrivate × serverPublic

  To compute this, they'd need EITHER private key.
  Given only the public keys, finding the private key requires
  solving the ECDLP (Elliptic Curve Discrete Logarithm Problem).
  For P-256, this requires ~2¹²⁸ operations — infeasible.

  VERDICT: PROTECTED ✓
```

### Attack: Replay (Resending Captured Upload)

```
Attacker captures a valid POST /api/photos request and resends it.

  SessionKeyStore.getAndRemove(sessionId):
    First call:  Returns the KeyPair (legitimate request)
    Second call: Returns Optional.empty() (entry already removed)
                 → CryptoException → 400 BAD_REQUEST

  The atomicity of ConcurrentHashMap.remove() ensures that even
  simultaneous replay attempts result in only ONE success.

  VERDICT: PROTECTED ✓
```

### Attack: Ciphertext Tampering

```
Attacker intercepts the upload and flips bits in the ciphertext.

  Server runs AES-GCM decrypt:
    cipher.doFinal(tamperedCiphertext)
    → GCM recomputes the authentication tag
    → Computed tag ≠ received tag (last 16 bytes of ciphertext)
    → AEADBadTagException
    → CryptoException("AES-GCM decryption failed — data may be tampered")
    → 400 BAD_REQUEST

  Even flipping a SINGLE BIT causes the tag to mismatch.
  The tag comparison is constant-time (Java's implementation)
  to prevent timing attacks.

  VERDICT: PROTECTED ✓
```

### Attack: Session ID Guessing

```
Attacker tries to guess a valid sessionId to steal someone's session.

  Session IDs are UUID v4: 122 random bits (from SecureRandom).
  Probability of guessing a valid ID: 1 / 2¹²² ≈ 1 / 5.3 × 10³⁶

  With max 1000 active sessions:
  Probability per guess: 1000 / 2¹²² ≈ 1.9 × 10⁻³⁴

  Even at 1 billion guesses/second for 100 years:
  Total guesses: ~3.15 × 10¹⁸
  Probability of any hit: ~6 × 10⁻¹⁶ (negligible)

  VERDICT: PROTECTED ✓
```

### Attack: Resource Exhaustion (Session Flooding)

```
Attacker creates millions of sessions to exhaust server memory.

  Mitigation: SessionKeyStore enforces maxActive (default: 1000).
  Once at capacity: IllegalStateException → 429 Too Many Requests.

  Memory per session: ~500 bytes (EC key pair + metadata)
  At 1000 sessions: ~500 KB — negligible.

  Additionally, sessions auto-expire after 5 minutes (TTL)
  and the scheduled purge runs every 60 seconds.

  Limitation: No rate limiting per IP. In production, add
  a rate limiter (Spring's @RateLimiter, nginx limit_req, etc.)

  VERDICT: PARTIALLY PROTECTED (capped but no rate limiting)
```

---

## 8.3 Forward Secrecy

### Definition

If a long-term secret (e.g., the server's master key) is compromised at time T, can an attacker decrypt photos uploaded before time T?

### Analysis

```
Scenario: Attacker obtains the master key at time T.

  Photos uploaded BEFORE T:
  ┌──────────────────────────────────────────────────────────────────┐
  │ The stored ciphertext uses the master key → attacker CAN decrypt │
  │ the AT-REST layer.                                               │
  │                                                                   │
  │ But can they decrypt the TRANSPORT layer (intercepted traffic)?  │
  │                                                                   │
  │ Transport layer used ephemeral ECDH keys:                        │
  │ - Server's ECDH private key → existed only in SessionKeyStore    │
  │   → deleted after single use (getAndRemove)                      │
  │   → never persisted to disk                                      │
  │   → gone from memory after GC                                    │
  │                                                                   │
  │ - Client's ECDH private key → existed only in CryptoKey object   │
  │   → never extractable                                            │
  │   → garbage collected after the function returned                 │
  │                                                                   │
  │ Without the ephemeral private keys, the transport layer           │
  │ ciphertext is UNBREAKABLE even with the master key.              │
  │                                                                   │
  │ The master key compromise lets them decrypt STORED data           │
  │ (at-rest layer) but NOT intercepted traffic (transport layer).   │
  └──────────────────────────────────────────────────────────────────┘

  VERDICT: Transport layer has FORWARD SECRECY ✓
           At-rest layer does NOT (same master key across time)
```

---

## 8.4 What This Protocol Does NOT Protect Against

### Active Man-in-the-Middle (MITM)

```
If an attacker can intercept AND modify traffic:

  Client ──── Attacker ──── Server

  1. Client requests session
  2. Attacker intercepts server's public key
  3. Attacker generates their OWN key pair
  4. Attacker sends THEIR public key to the client
  5. Client encrypts with attacker's key (thinking it's the server's)
  6. Attacker decrypts, re-encrypts with server's key, forwards

  Prevention: HTTPS with proper certificate validation.
  Our protocol ASSUMES HTTPS is the transport layer.
  Without HTTPS, ECDH alone does not authenticate the server.
```

### Compromised Browser Environment

```
If the user's machine has malware:
  - Malware can read the photo BEFORE encryption (from the canvas/webcam)
  - Malware can hook into Web Crypto and extract keys
  - Malware can modify the JavaScript to skip encryption entirely

  No client-side encryption scheme can protect against a compromised client.
  This is a fundamental limitation of all browser-based crypto.
```

### Compromised Server

```
The server sees the plaintext photo (briefly) between:
  - ECDH decryption (transport layer removed)
  - Master key encryption (at-rest layer applied)

A compromised server could exfiltrate the plaintext during this window.

For TRUE end-to-end encryption (server never sees plaintext),
the RECIPIENT would need their own key pair, and the client
would encrypt directly to the recipient — never to the server.
This would be a different architecture entirely.
```

---

## 8.5 Common Implementation Pitfalls

### Pitfall 1: HKDF Parameter Mismatch

```
Symptom: Server decryption always fails with "AES-GCM decryption failed"
Cause:   Client and server derive different AES keys

Check:
  ✗ salt encoding mismatch (UTF-8 vs UTF-16 vs Latin-1)
  ✗ info string differs ("photo-enc-v1" vs "photo_enc_v1")
  ✗ length units confused (32 bytes vs 32 bits)
  ✗ HKDF extract: salt/IKM roles swapped
```

### Pitfall 2: Base64 vs Base64url Confusion

```
Two different encodings used in this system:

  JWK coordinates (x, y):  base64url (- _ no padding)
    Java:    Base64.getUrlEncoder().withoutPadding()
    Browser: Web Crypto handles this internally in JWK format

  IV parameter:  standard base64 (+ / = padding)
    Browser: btoa()
    Java:    Base64.getDecoder()

  Mixing these up → garbled bytes → wrong IV or wrong public key → decryption failure
```

### Pitfall 3: BigInteger Byte Padding

```
Java's BigInteger.toByteArray() can return:
  31 bytes (if high byte < 0x80 and next byte is zero)
  32 bytes (normal case)
  33 bytes (if high bit is 1, adds 0x00 sign prefix)

JWK requires EXACTLY 32 bytes for P-256 coordinates.

Without toFixedLength(): some keys will produce wrong JWK → client
can't reconstruct the EC point → protocol fails intermittently
(only when the BigInteger happens to be 31 or 33 bytes).

This bug is particularly insidious because it only manifests ~50% of the time
(when the high bit happens to be 1).
```

### Pitfall 4: IV Reuse

```
AES-GCM with the same (key, IV) pair used twice:
  → Complete loss of confidentiality AND integrity
  → Attacker can XOR ciphertexts to recover plaintexts
  → Attacker can forge authentication tags

Why we're safe:
  - Each session derives a DIFFERENT AES key (unique ECDH + unique sessionId)
  - Each encryption uses a RANDOM 12-byte IV
  - Sessions are single-use (key consumed after one upload)
  - Even if two uploads had the same IV bytes, different keys = safe
```

### Pitfall 5: Not Consuming Sessions

```
If getAndRemove() were replaced with get() (not removing):
  → Same session could be used for multiple uploads
  → Attacker captures request, replays it → duplicate photos
  → If same (key, IV) reused → catastrophic IV reuse

The atomic remove is essential for replay protection.
```

**Next:** [09 — Testing Strategy](./09-testing-strategy.md)
