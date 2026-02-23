# 05 — Backend Implementation Details

Line-by-line walkthrough of every Java class in the ECDH photo encryption system.

---

## 5.1 KeyExchangeService — The Crypto Engine

**File:** `src/main/java/com/example/crypto/service/KeyExchangeService.java`

This is the heart of the system — all cryptographic operations live here.

### Constants (lines 19-25)

```java
private static final String EC_ALGORITHM = "EC";
private static final String ECDH_ALGORITHM = "ECDH";
private static final String CURVE = "secp256r1";       // = P-256 = prime256v1
private static final String HKDF_INFO = "photo-enc-v1"; // protocol binding string
private static final int AES_KEY_LENGTH = 32;            // 32 bytes = 256 bits
private static final int GCM_TAG_BITS = 128;             // 16-byte auth tag
private static final int GCM_IV_LENGTH = 12;             // 96-bit IV (GCM optimal)
```

`"secp256r1"` is the OpenSSL/Java name for the NIST P-256 curve. In Web Crypto it's called `"P-256"`. Both refer to the identical curve — just different naming conventions from SECG vs NIST.

### generateEcKeyPair() — lines 27-35

```java
public KeyPair generateEcKeyPair() {
    KeyPairGenerator kpg = KeyPairGenerator.getInstance(EC_ALGORITHM);
    kpg.initialize(new ECGenParameterSpec(CURVE));
    return kpg.generateKeyPair();
}
```

**What happens internally:**
1. `KeyPairGenerator.getInstance("EC")` — gets the JCA provider's EC implementation
2. `ECGenParameterSpec("secp256r1")` — tells it which curve to use
3. `generateKeyPair()` — the provider's `SecureRandom` generates a random 256-bit scalar `d`, computes `Q = d × G` (the public point), wraps both as `ECPrivateKey` and `ECPublicKey`

**Why not `new SecureRandom()` explicitly?** The `KeyPairGenerator` uses its own `SecureRandom` instance internally. No need to provide one — the default is cryptographically secure.

### deriveSharedKey() — lines 37-52

```java
public byte[] deriveSharedKey(PrivateKey privateKey, PublicKey publicKey, String sessionId) {
    KeyAgreement ka = KeyAgreement.getInstance(ECDH_ALGORITHM);
    ka.init(privateKey);                    // our private key
    ka.doPhase(publicKey, true);            // their public key, true = last phase
    byte[] sharedSecret = ka.generateSecret(); // raw ECDH output (32 bytes)

    byte[] salt = sessionId.getBytes(StandardCharsets.UTF_8);
    byte[] info = HKDF_INFO.getBytes(StandardCharsets.UTF_8);
    return hkdfSha256(sharedSecret, salt, info, AES_KEY_LENGTH);
}
```

**`KeyAgreement` lifecycle:**
- `init(privateKey)` — loads our side's private scalar
- `doPhase(publicKey, true)` — performs the EC point multiplication with the other side's public point. The `true` means "this is the final phase" (ECDH is single-phase, unlike multi-party DH)
- `generateSecret()` — extracts the x-coordinate of the resulting shared point as a byte array

**Why `StandardCharsets.UTF_8`?** The salt and info must be encoded identically on both sides. UTF-8 is the standard encoding, and Web Crypto's `TextEncoder` also produces UTF-8. Using platform-default encoding would be a bug — different OSes might use different defaults.

### decryptClientPhoto() — lines 54-68

```java
public byte[] decryptClientPhoto(byte[] derivedKey, byte[] iv, byte[] ciphertext) {
    if (iv.length != GCM_IV_LENGTH) {
        throw new CryptoException("IV must be " + GCM_IV_LENGTH + " bytes, got " + iv.length);
    }
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    SecretKeySpec keySpec = new SecretKeySpec(derivedKey, "AES");
    cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
    return cipher.doFinal(ciphertext);
}
```

**IV validation:** We check length explicitly because passing a wrong-length IV to `GCMParameterSpec` would throw a cryptic `InvalidAlgorithmParameterException`. Our explicit check gives a clear error message.

**`"AES/GCM/NoPadding"`:** The JCA cipher transformation string. GCM is a stream mode so it doesn't need padding — `NoPadding` is the only valid option.

**`GCMParameterSpec(128, iv)`:** The 128 is the auth tag length in **bits** (not bytes). This must match the tag length used during encryption (Web Crypto defaults to 128-bit tags).

**`doFinal(ciphertext)`:** This both verifies the authentication tag AND decrypts. If the tag doesn't match (tampered data), it throws `AEADBadTagException`, which we catch and wrap as `CryptoException`.

### hkdfSha256() — lines 75-104

```java
private byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) {
    // EXTRACT: PRK = HMAC-SHA256(salt, ikm)
    Mac extractMac = Mac.getInstance("HmacSHA256");
    extractMac.init(new SecretKeySpec(
        salt.length > 0 ? salt : new byte[32], "HmacSHA256"));
    byte[] prk = extractMac.doFinal(ikm);

    // EXPAND: OKM = T(1) || T(2) || ... truncated to length
    Mac expandMac = Mac.getInstance("HmacSHA256");
    expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));

    int hashLen = 32;
    int n = (int) Math.ceil((double) length / hashLen);
    byte[] okm = new byte[n * hashLen];
    byte[] t = new byte[0];

    for (int i = 1; i <= n; i++) {
        expandMac.reset();
        expandMac.update(t);             // T(i-1)
        expandMac.update(info);           // context string
        expandMac.update((byte) i);       // counter byte
        t = expandMac.doFinal();
        System.arraycopy(t, 0, okm, (i - 1) * hashLen, hashLen);
    }

    return Arrays.copyOf(okm, length);
}
```

**Why manual HKDF?** Java 17 has no built-in HKDF. It was added in Java 20+ as `HKDFParameterSpec`. Since our target is Java 17, we implement RFC 5869 manually using `HmacSHA256`. The implementation is ~30 lines — not worth pulling in BouncyCastle for.

**Extract phase:** `HMAC(key=salt, data=IKM)` — concentrates entropy. The salt is the HMAC key (not the data) per RFC 5869.

**Expand phase:** Iterates producing 32-byte blocks. For AES-256 (32 bytes), only one iteration (n=1) is needed. The counter byte `(byte) i` ensures each block is unique.

**Empty salt handling:** `salt.length > 0 ? salt : new byte[32]` — per RFC 5869, if no salt is provided, use a string of zeros of length HashLen. Our system always provides a non-empty salt (the sessionId).

---

## 5.2 SessionKeyStore — In-Memory Session Management

**File:** `src/main/java/com/example/crypto/service/SessionKeyStore.java`

### Data Structure (line 17-19)

```java
private record SessionEntry(KeyPair keyPair, Instant createdAt) {}
private final ConcurrentHashMap<String, SessionEntry> store = new ConcurrentHashMap<>();
```

**Why `ConcurrentHashMap`?** Multiple HTTP requests may arrive simultaneously. `ConcurrentHashMap` provides thread-safe operations without locking the entire map. Specifically, `remove()` is atomic — in a race condition where two threads try to consume the same session, only one will get the value.

**Why `record`?** Java 16+ records are immutable data carriers. Perfect for a cache entry that should never change after creation.

### store() — lines 28-34

```java
public String store(KeyPair keyPair) {
    if (store.size() >= maxActive) {
        throw new IllegalStateException("Maximum active sessions reached (" + maxActive + ")");
    }
    String sessionId = UUID.randomUUID().toString();
    store.put(sessionId, new SessionEntry(keyPair, Instant.now()));
    return sessionId;
}
```

**Max-active check:** Prevents memory exhaustion from excessive session creation. The check isn't perfectly atomic with the `put()` (it's a TOCTOU race), but the consequence of going slightly over the limit is benign — a few extra entries, not a security issue.

**UUID v4:** Generates a cryptographically random 128-bit identifier. The randomness makes session IDs unguessable — an attacker can't predict a valid sessionId.

### getAndRemove() — lines 37-46

```java
public Optional<KeyPair> getAndRemove(String sessionId) {
    SessionEntry entry = store.remove(sessionId);     // atomic remove-and-return
    if (entry == null) {
        return Optional.empty();                       // never existed or already consumed
    }
    if (!Instant.now().isBefore(entry.createdAt().plus(ttl))) {
        return Optional.empty();                       // expired
    }
    return Optional.of(entry.keyPair());
}
```

**Single-use guarantee:** `store.remove(sessionId)` atomically removes the entry and returns it. This means:
- If two threads call `getAndRemove("same-id")` simultaneously, only one gets the entry
- The other gets `null` → `Optional.empty()` → `CryptoException` → 400 response

**TTL check with `!isBefore`:** Equivalent to `>=` comparison. A session with 0-minute TTL expires immediately. We use `!isBefore` instead of `isAfter` to correctly handle the edge case where `now` exactly equals `createdAt + ttl`.

### purgeExpired() — lines 48-52

```java
@Scheduled(fixedRate = 60_000)
public void purgeExpired() {
    Instant cutoff = Instant.now().minus(ttl);
    store.entrySet().removeIf(e -> e.getValue().createdAt().isBefore(cutoff));
}
```

**Why scheduled cleanup?** Sessions that are never consumed (client navigated away, network failure) would leak memory forever. The scheduled task runs every 60 seconds and removes all entries older than TTL.

**`@Scheduled` + `@EnableScheduling`:** Spring's task scheduling. The `fixedRate = 60_000` means "every 60 seconds from the start of the previous invocation."

---

## 5.3 PhotoUploadService — Orchestration

**File:** `src/main/java/com/example/crypto/service/PhotoUploadService.java`

This service contains zero cryptographic logic. It orchestrates the other services.

```java
public String processUpload(String sessionId, Map<String, ?> clientPublicKeyJwk,
                            byte[] iv, byte[] encryptedPhoto) {
    // 1. Retrieve server key (single-use, atomic)
    KeyPair serverKeyPair = sessionKeyStore.getAndRemove(sessionId)
            .orElseThrow(() -> new CryptoException("Session not found or expired: " + sessionId));

    // 2. Parse client's JWK → ECPublicKey
    ECPublicKey clientPublicKey = JwkUtil.jwkToEcPublicKey(clientPublicKeyJwk);

    // 3. ECDH + HKDF → AES key
    byte[] derivedKey = keyExchangeService.deriveSharedKey(
            serverKeyPair.getPrivate(), clientPublicKey, sessionId);

    // 4. Decrypt (ECDH layer)
    byte[] plainPhoto = keyExchangeService.decryptClientPhoto(derivedKey, iv, encryptedPhoto);

    // 5. Re-encrypt (master key layer)
    byte[] storedEncrypted = photoEncryptionService.encrypt(plainPhoto);

    // 6. Generate ID (in production: persist storedEncrypted)
    return UUID.randomUUID().toString();
}
```

**Why a separate orchestration service?** Single Responsibility Principle. The controller handles HTTP parsing. The services handle crypto. This service wires them together. Each piece is independently testable.

---

## 5.4 JwkUtil — Key Format Conversion

**File:** `src/main/java/com/example/crypto/util/JwkUtil.java`

### ecPublicKeyToJwk() — lines 25-36

Converts a Java `ECPublicKey` to a JSON-compatible `Map<String, String>`.

**Key detail — `toFixedLength()` (lines 63-77):**

```java
private static byte[] toFixedLength(BigInteger value, int length) {
    byte[] bytes = value.toByteArray();
    if (bytes.length == length) return bytes;
    byte[] result = new byte[length];
    if (bytes.length > length) {
        // Strip leading zero byte (BigInteger sign bit)
        System.arraycopy(bytes, bytes.length - length, result, 0, length);
    } else {
        // Pad with leading zeros
        System.arraycopy(bytes, 0, result, length - bytes.length, bytes.length);
    }
    return result;
}
```

**Why this is necessary:** `BigInteger.toByteArray()` returns a two's-complement representation:
- If the high bit is 1, it prepends a `0x00` sign byte → **33 bytes** for a 32-byte value
- If the value is small, it may return fewer than 32 bytes → e.g., **31 bytes**

P-256 coordinates MUST be exactly 32 bytes in JWK encoding. This function handles both cases.

### jwkToEcPublicKey() — lines 38-61

The reverse conversion. Key steps:
1. Validate `crv == "P-256"` — reject unknown curves
2. Base64url decode `x` and `y` to byte arrays
3. `new BigInteger(1, bytes)` — the `1` means "treat as positive" (unsigned interpretation)
4. Build an `ECPoint` from the two coordinates
5. Get P-256 curve parameters via `AlgorithmParameters.getInstance("EC")`
6. Construct `ECPublicKeySpec` and use `KeyFactory` to produce the key object

---

## 5.5 Controllers

### KeyExchangeController (lines 29-36)

Single endpoint: `POST /api/crypto/sessions`. Calls three services in sequence (generate, store, serialize), returns JSON.

### PhotoUploadController (lines 31-46)

Single endpoint: `POST /api/photos`. Handles multipart parsing:
- `@RequestParam("sessionId")` → String
- `@RequestParam("clientPublicKey")` → String (JSON, parsed by Jackson)
- `@RequestParam("iv")` → String (base64, decoded to bytes)
- `@RequestParam("encryptedPhoto")` → `MultipartFile` (binary)

**Why `@RequestParam` for multipart?** Spring maps form-data parts to `@RequestParam` parameters. The `MultipartFile` type specifically handles binary file uploads.

### GlobalExceptionHandler (lines 13-26)

Maps exceptions to HTTP status codes:
- `CryptoException` → **400 Bad Request** — any crypto error (bad session, tampered data, wrong format)
- `IllegalStateException` → **429 Too Many Requests** — session capacity exceeded

Uses `@RestControllerAdvice` which applies to all controllers. Each handler returns an `ErrorResponse` record with consistent structure.

---

## 5.6 Configuration

### CryptoProperties (lines 1-67)

Binds to `crypto.*` in `application.yml`:

```yaml
crypto:
  master-key: dGhpcyBpcyBhIDMyLWJ5dGUga2V5ISEhMTIzNDU2Nzg=
  session:
    ttl-minutes: 5
    max-active: 1000
```

The nested `Session` class (lines 47-66) maps to `crypto.session.*`. Spring Boot's relaxed binding converts `ttl-minutes` → `ttlMinutes` and `max-active` → `maxActive`.

**`@PostConstruct validate()`** runs at startup and fails fast if the master key is missing or not exactly 32 bytes.

### WebConfig (lines 1-22)

Configures CORS for the React dev server at `http://localhost:5173`. In production, this would be the actual frontend domain.

### PhotoEncryptionService (pre-existing, untouched)

The master-key encryption service. Uses the same `AES/GCM/NoPadding` algorithm but with a different key (the long-lived master key) and different data format (version-prefixed).

**Next:** [06 — Frontend Implementation Details](./06-frontend-implementation.md)
