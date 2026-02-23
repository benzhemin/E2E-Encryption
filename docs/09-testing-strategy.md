# 09 — Testing Strategy

Every test class explained: what it tests, why, and what each assertion proves.

---

## 9.1 Test Overview

```
25 total tests:

  Pre-existing (9 tests):
  └── PhotoEncryptionServiceTest     — master-key AES-GCM encrypt/decrypt

  New unit tests (12 tests):
  ├── KeyExchangeServiceTest (5)     — ECDH roundtrip, tamper detection, IV validation
  ├── SessionKeyStoreTest (6)        — single-use, TTL, max-active, purge
  └── JwkUtilTest (3)               — ECPublicKey ↔ JWK roundtrip

  New integration test (2 tests):
  └── FullFlowIntegrationTest (2)    — end-to-end protocol + replay prevention

  All tests:  ./gradlew test  → 25 passed, 0 failed
```

---

## 9.2 KeyExchangeServiceTest

**File:** `src/test/java/com/example/crypto/service/KeyExchangeServiceTest.java`

### bothSidesDeriveTheSameKey

```
What it proves: The CORE ECDH property — both sides independently derive the same AES key.

  Setup:
    serverKp = generateEcKeyPair()
    clientKp = generateEcKeyPair()
    sessionId = "test-session-123"

  Act:
    serverDerived = deriveSharedKey(serverKp.private, clientKp.public, sessionId)
    clientDerived = deriveSharedKey(clientKp.private, serverKp.public, sessionId)

  Assert:
    serverDerived == clientDerived   (byte-for-byte identical)
    serverDerived.length == 32       (AES-256 = 32 bytes)

Why this matters: If this test fails, the ENTIRE protocol is broken. The client would
encrypt with one key and the server would try to decrypt with a different key.
```

### differentSessionIdsProduceDifferentKeys

```
What it proves: HKDF domain separation — different sessions = different keys.

  Setup: Same key pair, but sessionId "session-A" vs "session-B"

  Assert: key1 != key2

Why this matters: Ensures the sessionId salt in HKDF actually differentiates sessions.
Without this, all sessions with the same ECDH pair would share a key.
```

### encryptAndDecryptRoundtrip

```
What it proves: Full encrypt→decrypt cycle works end-to-end in Java.

  Simulates:
    1. Client derives key, encrypts with AES-GCM (using Java's Cipher API directly)
    2. Server derives key independently, decrypts with decryptClientPhoto()

  Assert: decrypted == original plaintext

Why this matters: Proves that the encryption format produced by a client-side
implementation (simulated in Java) is correctly consumed by the server's decrypt method.
```

### decryptDetectsTampering

```
What it proves: GCM authentication tag catches bit-flipping.

  Setup: Encrypt, then flip one bit in the ciphertext (ciphertext[0] ^= 0x01)

  Assert: decryptClientPhoto() throws CryptoException containing "tampered"

Why this matters: Proves integrity protection. An attacker who modifies the ciphertext
in transit cannot produce a valid photo on the server.
```

### decryptRejectsInvalidIvLength

```
What it proves: IV length validation catches wrong-size IVs early.

  Setup: 8-byte IV (instead of required 12)

  Assert: CryptoException containing "IV must be 12 bytes"

Why this matters: Wrong IV length would cause a cryptic JCA exception. Our explicit
validation gives a clear error message for debugging.
```

---

## 9.3 SessionKeyStoreTest

**File:** `src/test/java/com/example/crypto/service/SessionKeyStoreTest.java`

### storeAndRetrieve

```
What it proves: Basic store/retrieve lifecycle works.

  Assert: getAndRemove returns the same KeyPair that was stored.
```

### singleUse_secondGetReturnsEmpty

```
What it proves: THE core security property — sessions are single-use.

  Act:
    First getAndRemove(sessionId)  → present (key pair returned)
    Second getAndRemove(sessionId) → empty (already consumed)

Why this matters: Prevents replay attacks. Without single-use enforcement,
an attacker could re-upload the same encrypted photo repeatedly.
```

### unknownSessionReturnsEmpty

```
What it proves: Looking up a non-existent session fails gracefully.

  Assert: getAndRemove("nonexistent") → Optional.empty()
```

### maxActiveEnforced

```
What it proves: The max-active session cap prevents resource exhaustion.

  Setup: maxActive = 3, store 3 sessions

  Assert: Storing a 4th throws IllegalStateException("Maximum active sessions")

Why this matters: Without this, an attacker could create millions of sessions
to exhaust server memory.
```

### expiredSessionReturnsEmpty

```
What it proves: TTL expiration works.

  Setup: ttlMinutes = 0 (immediate expiration)

  Assert: getAndRemove() returns empty even though the session was just stored.

Why this matters: Sessions that are never consumed (client navigated away)
should not persist forever.
```

### purgeExpiredRemovesOldEntries

```
What it proves: The scheduled cleanup actually removes expired entries.

  Setup: ttlMinutes = 0, store 2 sessions

  Assert: After purgeExpired(), store size = 0

Why this matters: Without purging, expired-but-unconsumed sessions would
leak memory over time.
```

---

## 9.4 JwkUtilTest

**File:** `src/test/java/com/example/crypto/util/JwkUtilTest.java`

### ecPublicKeyToJwk_roundtrip

```
What it proves: Converting ECPublicKey → JWK → ECPublicKey preserves the key exactly.

  Assert: restored.affineX == original.affineX AND restored.affineY == original.affineY

Why this matters: If the roundtrip loses or corrupts data, the server's JWK response
would produce a different key when imported by the client, breaking ECDH.
```

### jwkContainsExpectedFields

```
What it proves: The JWK map has the correct structure for Web Crypto to consume.

  Assert: Map contains keys "kty", "crv", "x", "y"
          kty == "EC", crv == "P-256"
```

### multipleKeysProduceDifferentJwks

```
What it proves: Different EC key pairs produce different JWK representations.

  Assert: jwk1.x != jwk2.x (different keys have different coordinates)

Why this matters: Sanity check — ensures the key generation is actually random
and JwkUtil isn't accidentally returning a constant.
```

---

## 9.5 FullFlowIntegrationTest

**File:** `src/test/java/com/example/crypto/integration/FullFlowIntegrationTest.java`

Uses `@SpringBootTest` + `MockMvc` to test the complete protocol with real HTTP.

### fullEcdhEncryptUploadFlow

```
What it proves: The COMPLETE protocol works end-to-end.

  This test simulates a browser by implementing the client-side crypto in Java:

  Step 1: POST /api/crypto/sessions → parse response
  Step 2: Generate client EC key pair (in Java, simulating Web Crypto)
  Step 3: Reconstruct server public key from JWK response
  Step 4: ECDH key agreement (client side)
  Step 5: HKDF key derivation (client side, using the SAME manual HKDF)
  Step 6: AES-GCM encrypt a test photo
  Step 7: Build client JWK, base64-encode IV
  Step 8: POST /api/photos with all parameters

  Assert:
    Session creation: 200, sessionId not empty, serverPublicKey.kty == "EC"
    Photo upload: 200, photoId not empty, status == "encrypted"

Why this matters: This is the ULTIMATE proof that the protocol works. The test
intentionally re-implements the client-side crypto (rather than reusing server code)
to truly simulate a separate client. If both sides' independently-written HKDF
implementations produce the same key and decryption succeeds, the protocol is correct.
```

### replaySessionFails

```
What it proves: A session cannot be used twice (replay protection).

  Step 1: Create session
  Step 2: Upload encrypted photo → 200 (success)
  Step 3: Upload SAME request again → 400 BAD_REQUEST

  Assert:
    First upload: 200
    Second upload: 400, error == "BAD_REQUEST"

Why this matters: Proves the single-use guarantee at the HTTP level, not just
at the SessionKeyStore unit test level. Verifies that the full controller →
service → store chain correctly rejects replays.
```

---

## 9.6 What the Tests Do NOT Cover

| Gap | Why | Mitigation |
|-----|-----|------------|
| Browser Web Crypto integration | Can't run Web Crypto in JUnit | Manual testing with real browser |
| Actual network latency/failures | MockMvc is in-process | Production monitoring |
| Concurrent session creation race | Hard to reliably test TOCTOU | ConcurrentHashMap provides safety |
| Very large photos (>10MB) | Tests use small byte arrays | `spring.servlet.multipart.max-file-size` config |
| CORS behavior | MockMvc doesn't enforce CORS | Browser testing |

**Next:** [10 — Configuration & Operations](./10-configuration-operations.md)
