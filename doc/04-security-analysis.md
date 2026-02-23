# 04 — Security Analysis & Threat Model

> This document analyzes the security properties of the Photo Encryption Service,
> covering the threat model, attack surfaces, known limitations, and recommendations
> for production hardening.

---

## Table of Contents

1. [Threat Model](#1-threat-model)
2. [Security Properties Provided](#2-security-properties-provided)
3. [Attack Surface Analysis](#3-attack-surface-analysis)
4. [Known Limitations](#4-known-limitations)
5. [GCM-Specific Security Bounds](#5-gcm-specific-security-bounds)
6. [Key Management Considerations](#6-key-management-considerations)
7. [Production Hardening Checklist](#7-production-hardening-checklist)

---

## 1. Threat Model

### What We Protect Against

| Threat                                | Protected? | How |
|---------------------------------------|:----------:|-----|
| Unauthorized reading of photo data    | Yes | AES-256 encryption — ciphertext is indistinguishable from random |
| Tampered ciphertext                   | Yes | GCM 128-bit authentication tag detects any modification |
| Bit-flipping attacks                  | Yes | GCM auth tag invalidated by any ciphertext change |
| Padding oracle attacks                | Yes | GCM uses no padding (CTR mode) — no oracle possible |
| Replay attacks (same photo re-encrypted) | Partial | Different IV each time → different ciphertext, but service doesn't track previously seen ciphertexts |
| Key extraction from ciphertext        | Yes | AES-256 is computationally infeasible to brute-force (2^256 key space) |

### What We Do NOT Protect Against

| Threat                                | Why Not | Mitigation |
|---------------------------------------|---------|------------|
| Compromised server (key in memory)    | Key lives in JVM heap; root access = game over | Use HSM, or encrypted memory (SGX/SEV) |
| Key in application.yml committed to git | Development convenience; git history is forever | Use Vault/env vars in production |
| Side-channel attacks (timing)         | JCA's GCM does constant-time tag comparison, but JVM JIT may introduce timing variations | Use dedicated crypto hardware for highest assurance |
| Denial of service via large uploads   | In-memory processing; 1 GB photo = 1 GB heap | Add file size limits upstream |
| Metadata leakage (file size)          | Ciphertext length reveals plaintext length (±29 bytes) | Pad plaintext to fixed sizes if needed |
| Key rotation / re-encryption          | Not implemented — single static key | Add key versioning and re-encryption workflow |

### Trust Boundaries

```
┌───────────────────────────────────────────────────────────────────────┐
│                         TRUSTED ZONE                                 │
│                                                                      │
│  ┌─────────────┐     ┌──────────────────────┐     ┌──────────────┐  │
│  │ Application │────►│ PhotoEncryptionService │────►│ JCA/SunJCE   │  │
│  │ Code        │     │                      │     │ (AES-NI)     │  │
│  └─────────────┘     └──────────────────────┘     └──────────────┘  │
│         │                      │                                     │
│         │              ┌───────┴────────┐                            │
│         │              │ CryptoProperties│                           │
│         │              │ (master key)   │                            │
│         │              └────────────────┘                            │
│         │                                                            │
└─────────┼────────────────────────────────────────────────────────────┘
          │                    TRUST BOUNDARY
          │
┌─────────┼────────────────────────────────────────────────────────────┐
│         ▼                UNTRUSTED ZONE                              │
│                                                                      │
│  ┌─────────────┐     ┌──────────────┐     ┌──────────────────────┐  │
│  │ User-       │     │ Network      │     │ Storage              │  │
│  │ provided    │     │ (transit)    │     │ (disk, S3, DB)       │  │
│  │ photos      │     │              │     │                      │  │
│  └─────────────┘     └──────────────┘     └──────────────────────┘  │
│                                                                      │
│  Anything in this zone may be modified, observed, or replayed.       │
│  The encrypted format protects confidentiality and integrity of      │
│  data at rest and in transit (within the scope of the encryption).   │
└──────────────────────────────────────────────────────────────────────┘
```

---

## 2. Security Properties Provided

### Confidentiality (IND-CPA Security)

**Claim**: An attacker with access to the ciphertext cannot learn anything about the
plaintext (other than its length).

**Basis**: AES-256-GCM in CTR mode generates a keystream that is computationally
indistinguishable from random. XORing plaintext with this keystream produces ciphertext
that is also indistinguishable from random.

**Formal property**: IND-CPA (Indistinguishability under Chosen-Plaintext Attack).
Even if the attacker can choose plaintexts and see their ciphertexts, they cannot
distinguish the encryption of any new plaintext from random noise.

### Integrity (INT-CTXT Security)

**Claim**: An attacker cannot produce a valid ciphertext that decrypts successfully
without knowing the key.

**Basis**: The 128-bit GCM authentication tag is computed using GHASH with a key-derived
subkey H = AES(K, 0^128). Without knowing K, the attacker cannot compute valid tags.

**Forgery probability**: 2^-128 per attempt. This means an attacker would need ~2^128
attempts to forge a single valid message — computationally infeasible.

### Authenticity

**Claim**: If decrypt() succeeds, the data was produced by someone who knows the key.

**Basis**: This follows directly from INT-CTXT security. The authentication tag serves
as a proof of knowledge of the key.

---

## 3. Attack Surface Analysis

### Attack 1: Brute-Force Key Search

```
Key space: 2^256 = 1.15 × 10^77 possible keys

Assumptions:
  - Attacker has 1 billion (10^9) AES-capable computers
  - Each computer tries 10^12 keys per second (faster than any current hardware)
  - Combined throughput: 10^21 keys per second

Time to exhaust key space:
  2^256 / 10^21 = 1.15 × 10^56 seconds
                ≈ 3.65 × 10^48 years
                ≈ 2.6 × 10^38 × age of universe

Verdict: INFEASIBLE (by a margin of ~10^38)
```

### Attack 2: IV Collision (Birthday Attack)

```
IV space: 2^96 = 7.9 × 10^28 possible IVs (12 random bytes)

Birthday bound: ~2^48 encryptions before 50% collision probability

If encrypting 1,000 photos/second continuously:
  2^48 / 1000 / 86400 / 365.25 = ~8,925 years

Verdict: SAFE for any realistic workload within a single key's lifetime.

Mitigation: Rotate keys periodically (yearly or after 2^32 encryptions, whichever first).
```

### Attack 3: Ciphertext Manipulation

```
Attacker modifies byte N of the ciphertext.

Result:
  1. Decryption produces corrupted plaintext (XOR with wrong keystream is meaningless).
  2. GHASH recomputed over modified ciphertext → different tag.
  3. Tag comparison fails → AEADBadTagException.
  4. CryptoException thrown, no data returned.

Verdict: DETECTED. Attacker gains no information.
```

### Attack 4: Chosen-Ciphertext Attack (CCA)

```
Attacker submits crafted ciphertexts and observes the error.

In our implementation:
  - All crypto failures produce the SAME error message:
    "Decryption failed — data may be tampered or key mismatch"
  - No distinction between wrong key, tampered data, bad tag, etc.
  - No partial plaintext is ever returned.

Verdict: MITIGATED. No oracle is available.
```

### Attack 5: Side-Channel (Timing)

```
JCA/SunJCE implementation details:
  - Tag comparison uses MessageDigest.isEqual() which is constant-time.
  - AES-NI hardware instructions have data-independent timing.
  - However, JVM JIT compilation can introduce micro-timing variations.
  - GC pauses add noise that actually helps defend against timing attacks.

Verdict: LOW RISK for server-side applications.
         For the highest assurance, use a dedicated crypto library (like Tink)
         that explicitly addresses side-channel resistance.
```

---

## 4. Known Limitations

### 4.1 Single Key (No Key Rotation)

The service uses a single master key for all operations. In production:
- Keys should be rotated periodically (annually, or after a breach).
- Old ciphertexts need re-encryption with the new key.
- A key versioning system (key ID in the header) enables gradual migration.

**Recommended enhancement**: Add a `keyId` field to the wire format header.

```
Future format v2:
  [1-byte version=2][4-byte keyId][12-byte IV][ciphertext+tag]
```

### 4.2 No Key Derivation (KEK/DEK Pattern)

A more sophisticated architecture uses:
- **KEK (Key Encryption Key)**: The master key, used only to encrypt DEKs.
- **DEK (Data Encryption Key)**: A random key generated per photo, encrypted with the KEK.

```
Envelope Encryption:

  1. Generate random DEK (per photo)
  2. Encrypt photo with DEK         → ciphertext
  3. Encrypt DEK with KEK (master)  → encrypted_DEK
  4. Store: [encrypted_DEK][ciphertext]

Benefits:
  - Key rotation only requires re-encrypting DEKs (small), not all photos (huge).
  - Each photo has a unique key, limiting blast radius of any single key compromise.
  - Master key is used rarely, reducing exposure.
```

This is how AWS S3 SSE-KMS, Google Cloud KMS, and Azure Key Vault work.
Our service uses the simpler "direct key" model, which is suitable for smaller-scale
deployments where key rotation frequency is low.

### 4.3 In-Memory Processing

`Files.readAllBytes()` loads the entire file into JVM heap. For a 50 MB photo,
this requires ~100 MB of heap (original + encrypted). This limits:
- Maximum photo size (bounded by available heap).
- Concurrent encryption throughput (many large photos = many large allocations).

For large files, a streaming approach using `CipherInputStream`/`CipherOutputStream`
is more memory-efficient but adds complexity, especially with GCM (the auth tag is
only available after all data is processed).

### 4.4 No Associated Data (AAD)

GCM supports Associated Data — unencrypted metadata that is covered by the auth tag.
Our service doesn't use AAD. Potential uses:
- Photo metadata (filename, content type, upload timestamp).
- User ID (ensures a photo can't be "moved" between users).
- Service version (prevents cross-service decryption).

Adding AAD is straightforward: call `cipher.updateAAD(aadBytes)` before `doFinal()`.

---

## 5. GCM-Specific Security Bounds

### Maximum Data Per Key

NIST SP 800-38D specifies these limits for AES-GCM with 96-bit (12-byte) IVs:

| Parameter                      | Limit | Our Usage |
|--------------------------------|-------|-----------|
| Max invocations per key        | 2^32 (with random IV, for safety margin) | Well within limit for photo service |
| Max data per single encryption | ~64 GB (2^39 - 256 bits) | Photos are typically < 50 MB |
| Max total data per key         | No explicit limit (but IV collision risk grows) | Rotate key before 2^32 encryptions |

### Why 2^32 (Not 2^48) for Practical Limit?

While the birthday bound for 96-bit IVs is ~2^48, NIST recommends a more conservative
2^32 invocations per key to maintain a negligible (< 2^-32) collision probability.

```
Collision probability after N encryptions with random 96-bit IVs:

  P(collision) ≈ N^2 / (2 × 2^96)

  N = 2^32:  P ≈ 2^64 / 2^97 = 2^-33  ≈ 1 in 8.6 billion  (negligible)
  N = 2^40:  P ≈ 2^80 / 2^97 = 2^-17  ≈ 1 in 131,072      (concerning)
  N = 2^48:  P ≈ 2^96 / 2^97 = 2^-1   = 50%                (unacceptable)
```

### What Happens If IV Collides?

If the same IV is used twice with the same key:

1. **XOR of plaintexts is leaked**: `C1 ⊕ C2 = P1 ⊕ P2` (because same keystream).
2. **GHASH key H is recoverable**: From two ciphertext/tag pairs with the same IV,
   an attacker can solve for H using polynomial arithmetic in GF(2^128).
3. **Universal forgery becomes possible**: With H, the attacker can forge valid
   authentication tags for arbitrary ciphertexts.

This is why IV reuse is considered a **catastrophic failure** for GCM.

---

## 6. Key Management Considerations

### Key Generation

```bash
# Correct: cryptographically random key
openssl rand -base64 32

# WRONG: derived from a password without PBKDF2/Argon2
echo -n "mypassword" | sha256sum | base64  # DO NOT DO THIS
# Why wrong: passwords have low entropy. Even SHA-256 of a weak password
# is vulnerable to dictionary attacks.

# WRONG: predictable seed
python3 -c "import random; random.seed(42); print(bytes(random.randbytes(32)).hex())"
# Why wrong: random.seed(42) is deterministic. Anyone who knows the seed knows the key.
```

### Key Storage Security

```
┌────────────────────────────────────────────────────────────────────┐
│                    Defense in Depth                                │
│                                                                    │
│  Layer 1: Access Control                                          │
│  └─ Only the application service account can read the key          │
│  └─ No developer should have production key access                 │
│                                                                    │
│  Layer 2: Encryption at Rest                                      │
│  └─ Key is stored encrypted in Vault/KMS                          │
│  └─ Vault's own encryption key is in HSM                          │
│                                                                    │
│  Layer 3: Audit Logging                                           │
│  └─ Every key access is logged with timestamp, source IP, identity │
│  └─ Alerts on unusual access patterns                             │
│                                                                    │
│  Layer 4: Rotation                                                │
│  └─ Keys are rotated on a schedule (e.g., annually)               │
│  └─ Old keys are preserved (read-only) for decrypting old data    │
│  └─ New encryptions always use the latest key                     │
│                                                                    │
│  Layer 5: Monitoring                                              │
│  └─ Detect and alert on decryption failures (potential tampering)  │
│  └─ Monitor for volume anomalies (mass decryption = data exfil?)  │
└────────────────────────────────────────────────────────────────────┘
```

---

## 7. Production Hardening Checklist

| # | Item | Status | Priority |
|---|------|--------|----------|
| 1 | Move master key from application.yml to Vault/KMS/env var | Required | Critical |
| 2 | Add file size limit before encryption (prevent OOM) | Required | High |
| 3 | Add metrics: encryption count, decryption count, failure count | Recommended | High |
| 4 | Add key rotation support (key ID in header) | Recommended | High |
| 5 | Implement envelope encryption (KEK/DEK) for large-scale use | Optional | Medium |
| 6 | Add rate limiting on decryption failures (slow down oracle attempts) | Recommended | Medium |
| 7 | Log decryption failures (tamper detection monitoring) | Recommended | Medium |
| 8 | Add streaming support for large files (>100 MB) | Optional | Low |
| 9 | Consider AAD for binding metadata to ciphertext | Optional | Low |
| 10 | Conduct external security audit / penetration test | Recommended | High |
