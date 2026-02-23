# 04 — Frontend-Backend Calling Sequence

Ultra-detailed sequence tracing every operation from button click to stored ciphertext.

---

## 4.1 High-Level Sequence Diagram

```
  User          PhotoCapture     useSecurePhoto    apiService    cryptoService    Server
   │             (.tsx)           Capture (hook)    (.ts)         (.ts)           (Spring)
   │                │                  │               │              │               │
   │  click         │                  │               │              │               │
   │ "Capture"      │                  │               │              │               │
   │───────────────►│                  │               │              │               │
   │                │  getScreenshot() │               │              │               │
   │                │  → dataURL       │               │              │               │
   │                │──captureAndUpload(dataURL)──────►│              │               │
   │                │                  │               │              │               │
   │                │                  │  status='encrypting'         │               │
   │                │                  │               │              │               │
   │                │                  │  ┌─ Convert dataURL to bytes │               │
   │                │                  │  └─ fetch(dataURL)→blob→Uint8Array           │
   │                │                  │               │              │               │
   │                │                  │  createSession()             │               │
   │                │                  │──────────────►│              │               │
   │                │                  │               │  POST /api/crypto/sessions   │
   │                │                  │               │─────────────────────────────►│
   │                │                  │               │              │   generate    │
   │                │                  │               │              │   ECDH pair   │
   │                │                  │               │              │   store in    │
   │                │                  │               │              │   memory      │
   │                │                  │               │  {sessionId, serverPublicKey}│
   │                │                  │               │◄─────────────────────────────│
   │                │                  │  session      │              │               │
   │                │                  │◄──────────────│              │               │
   │                │                  │               │              │               │
   │                │                  │  encryptForUpload(serverPubKey, sessionId, bytes)
   │                │                  │──────────────────────────────►               │
   │                │                  │               │              │  1. genKey    │
   │                │                  │               │              │  2. importKey │
   │                │                  │               │              │  3. deriveBits│
   │                │                  │               │              │  4. HKDF      │
   │                │                  │               │              │  5. encrypt   │
   │                │                  │               │              │  6. exportKey │
   │                │                  │  {iv, ciphertext, clientPubKey}              │
   │                │                  │◄──────────────────────────────               │
   │                │                  │               │              │               │
   │                │                  │  status='uploading'          │               │
   │                │                  │               │              │               │
   │                │                  │  uploadEncryptedPhoto(...)   │               │
   │                │                  │──────────────►│              │               │
   │                │                  │               │  POST /api/photos (multipart)│
   │                │                  │               │─────────────────────────────►│
   │                │                  │               │              │  retrieve key │
   │                │                  │               │              │  ECDH derive  │
   │                │                  │               │              │  AES decrypt  │
   │                │                  │               │              │  re-encrypt   │
   │                │                  │               │  {photoId, status}           │
   │                │                  │               │◄─────────────────────────────│
   │                │                  │  result       │              │               │
   │                │                  │◄──────────────│              │               │
   │                │                  │               │              │               │
   │                │                  │  status='success'            │               │
   │                │                  │  photoId=result.photoId      │               │
   │                │                  │               │              │               │
   │  "Photo uploaded                  │               │              │               │
   │   ID: f7e3..."│                  │               │              │               │
   │◄───────────────│                  │               │              │               │
```

---

## 4.2 Phase 1: Button Click → Data URL → Bytes

### What triggers the flow

```
PhotoCapture.tsx:15-20

  const handleCapture = useCallback(() => {
    const imageSrc = webcamRef.current?.getScreenshot();  // ①
    if (imageSrc) {
      captureAndUpload(imageSrc);                          // ②
    }
  }, [captureAndUpload]);

  ① react-webcam captures the current video frame as a JPEG data URL:
     "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAA..."

     This is a base64-encoded JPEG, prefixed with the MIME type.
     A typical 640x480 webcam frame is ~30-80 KB.

  ② Passes the data URL string to the hook's captureAndUpload function.
```

### Converting data URL to binary bytes

```
useSecurePhotoCapture.ts:25-28

  const response = await fetch(photoDataUrl);                    // ①
  const photoBlob = await response.blob();                       // ②
  const photoBytes = new Uint8Array(await photoBlob.arrayBuffer()); // ③

  ① fetch() can handle data: URLs — it decodes the base64 internally.
     No HTTP request is made; the browser resolves it locally.

  ② .blob() returns a Blob object containing the raw JPEG bytes.

  ③ .arrayBuffer() → ArrayBuffer → Uint8Array
     Now we have the raw binary JPEG data as a typed array.

  Memory state at this point:
  ┌──────────────────────────────────────┐
  │ photoBytes: Uint8Array               │
  │ Length: ~30,000-80,000 bytes         │
  │ Content: raw JPEG (0xFF 0xD8 0xFF...) │
  │ Location: browser heap memory         │
  └──────────────────────────────────────┘
```

---

## 4.3 Phase 2: Session Creation (HTTP Round-Trip)

### Frontend request

```
apiService.ts:16-22

  const res = await fetch('/api/crypto/sessions', { method: 'POST' });

  HTTP request:
    POST /api/crypto/sessions HTTP/1.1
    Host: localhost:5173          (Vite dev server)
    Content-Length: 0

  Vite proxy forwards to:
    POST http://localhost:8080/api/crypto/sessions
```

### Backend processing

```
KeyExchangeController.java:29-36

  @PostMapping("/sessions")
  public ResponseEntity<KeyExchangeResponse> createSession() {
      KeyPair keyPair = keyExchangeService.generateEcKeyPair();      // ①
      String sessionId = sessionKeyStore.store(keyPair);              // ②
      Map<String, String> jwk = JwkUtil.ecPublicKeyToJwk(            // ③
          (ECPublicKey) keyPair.getPublic());
      return ResponseEntity.ok(new KeyExchangeResponse(sessionId, jwk));
  }

  ① KeyExchangeService.generateEcKeyPair() [line 27-35]
     KeyPairGenerator.getInstance("EC")
     .initialize(ECGenParameterSpec("secp256r1"))
     .generateKeyPair()
     → KeyPair containing:
       - ECPrivateKey (256-bit scalar, held in JVM memory)
       - ECPublicKey (x,y point on P-256, 64 bytes total)

  ② SessionKeyStore.store(keyPair) [line 28-34]
     - Checks: store.size() < maxActive (1000)
       If at capacity → IllegalStateException → 429 response
     - Generates: UUID.randomUUID().toString()
       e.g., "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
     - Stores: ConcurrentHashMap.put(sessionId, SessionEntry(keyPair, Instant.now()))
     - Returns: sessionId string

  ③ JwkUtil.ecPublicKeyToJwk(publicKey) [line 25-36]
     - Extracts ECPoint.getW() → (affineX, affineY) as BigIntegers
     - Converts each to exactly 32 bytes via toFixedLength()
       (handles BigInteger sign-byte padding/trimming)
     - Base64url encodes each (no padding)
     - Returns: {"kty":"EC", "crv":"P-256", "x":"...", "y":"..."}
```

### Server-side memory state after session creation

```
  SessionKeyStore.store (ConcurrentHashMap):
  ┌──────────────────────────────────────────────────────┐
  │ "a1b2c3d4-..." → SessionEntry {                      │
  │   keyPair: KeyPair {                                  │
  │     private: ECPrivateKey (256-bit scalar)            │
  │     public:  ECPublicKey (x,y on P-256)               │
  │   },                                                  │
  │   createdAt: 2026-02-19T10:30:00.000Z                │
  │ }                                                     │
  │                                                       │
  │ This entry will be:                                   │
  │ - DELETED on first getAndRemove() call (single-use)  │
  │ - OR auto-expired after 5 minutes (TTL)               │
  │ - OR purged by scheduled cleanup (every 60s)          │
  └──────────────────────────────────────────────────────┘
```

### Response to frontend

```
  HTTP/1.1 200 OK
  Content-Type: application/json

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

---

## 4.4 Phase 3: Client-Side Encryption (Six Web Crypto Operations)

```
cryptoService.ts encryptForUpload() — every crypto.subtle call:

  ┌─────────────────────────────────────────────────────────────────────┐
  │                                                                     │
  │  OPERATION 1: Generate client ECDH key pair  [line 22-26]          │
  │  ─────────────────────────────────────────                          │
  │  crypto.subtle.generateKey(                                         │
  │    { name: 'ECDH', namedCurve: 'P-256' },                         │
  │    true,           // extractable — need to export public key later │
  │    ['deriveBits']  // usage — will use for ECDH derivation          │
  │  )                                                                  │
  │  → CryptoKeyPair {                                                  │
  │      publicKey:  CryptoKey [EC P-256, extractable, no usages]       │
  │      privateKey: CryptoKey [EC P-256, extractable, deriveBits]      │
  │    }                                                                │
  │                                                                     │
  │  The browser's crypto engine generates a random 256-bit scalar      │
  │  and computes the corresponding point. The raw key bytes are NOT    │
  │  directly accessible — they're wrapped in CryptoKey objects.        │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 2: Import server's public key  [line 29-35]             │
  │  ────────────────────────────────────────                           │
  │  crypto.subtle.importKey(                                           │
  │    'jwk',                                                           │
  │    { ...serverPublicKeyJwk, key_ops: [] },                         │
  │    { name: 'ECDH', namedCurve: 'P-256' },                         │
  │    false,  // non-extractable (don't need to export it)             │
  │    []      // no usages (it's the remote party's key)               │
  │  )                                                                  │
  │  → CryptoKey [EC P-256, non-extractable, no usages]                │
  │                                                                     │
  │  The key_ops: [] spread is necessary because Web Crypto             │
  │  validates that key_ops aligns with the usages parameter.          │
  │  The server doesn't send key_ops, so we explicitly set it empty.   │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 3: ECDH deriveBits  [line 38-42]                        │
  │  ──────────────────────────────                                     │
  │  crypto.subtle.deriveBits(                                          │
  │    { name: 'ECDH', public: serverPublicKey },                      │
  │    clientKeyPair.privateKey,                                        │
  │    256                  // output length in bits                     │
  │  )                                                                  │
  │  → ArrayBuffer (32 bytes)                                          │
  │                                                                     │
  │  INTERNALLY:                                                        │
  │    sharedPoint = clientPrivateScalar × serverPublicPoint            │
  │    result = sharedPoint.x (the x-coordinate, 32 bytes)             │
  │                                                                     │
  │  This is the raw ECDH shared secret. Both sides will compute        │
  │  the same value because:                                            │
  │    client: a × (b×G) = (a·b)×G                                    │
  │    server: b × (a×G) = (b·a)×G = (a·b)×G  ← same point           │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 4a: Import as HKDF key material  [line 45-51]           │
  │  ──────────────────────────────────────────                         │
  │  crypto.subtle.importKey(                                           │
  │    'raw',                                                           │
  │    sharedBits,     // the 32-byte ECDH output                      │
  │    'HKDF',                                                          │
  │    false,          // non-extractable                                │
  │    ['deriveKey']   // will use for HKDF derivation                  │
  │  )                                                                  │
  │  → CryptoKey [HKDF, non-extractable, deriveKey]                    │
  │                                                                     │
  │  This wraps the raw bytes as an HKDF input key. Web Crypto          │
  │  requires this intermediate step — you can't pass raw bytes         │
  │  directly to deriveKey.                                             │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 4b: HKDF → AES-256-GCM key  [line 55-61]               │
  │  ──────────────────────────────────────                             │
  │  crypto.subtle.deriveKey(                                           │
  │    {                                                                │
  │      name: 'HKDF',                                                 │
  │      hash: 'SHA-256',                                               │
  │      salt: TextEncoder.encode(sessionId),   // e.g., 36 bytes      │
  │      info: TextEncoder.encode('photo-enc-v1') // 12 bytes          │
  │    },                                                               │
  │    hkdfKey,                                                         │
  │    { name: 'AES-GCM', length: 256 },        // output key type     │
  │    false,          // non-extractable (IMPORTANT for security)       │
  │    ['encrypt']     // will use for AES-GCM encryption               │
  │  )                                                                  │
  │  → CryptoKey [AES-GCM 256-bit, NON-EXTRACTABLE, encrypt]          │
  │                                                                     │
  │  The resulting key is non-extractable — JavaScript CANNOT read      │
  │  its raw bytes. Even crypto.subtle.exportKey() would throw.         │
  │  The key can ONLY be used for encrypt operations.                   │
  │                                                                     │
  │  HKDF internally:                                                   │
  │    Extract: PRK = HMAC-SHA256(key=salt, data=sharedBits)           │
  │    Expand:  OKM = HMAC-SHA256(key=PRK, data="" || info || 0x01)    │
  │    → 32 bytes of output key material                                │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 5: AES-256-GCM encryption  [line 64-69]                 │
  │  ────────────────────────────────────                               │
  │  const iv = crypto.getRandomValues(new Uint8Array(12));            │
  │  // 12 random bytes from the OS CSPRNG                              │
  │                                                                     │
  │  crypto.subtle.encrypt(                                             │
  │    { name: 'AES-GCM', iv },                                       │
  │    aesKey,                                                          │
  │    photoData        // Uint8Array of JPEG bytes                     │
  │  )                                                                  │
  │  → ArrayBuffer containing:                                          │
  │    [encrypted JPEG bytes] + [16-byte GCM auth tag]                 │
  │                                                                     │
  │  Size: input.length + 16 bytes                                      │
  │  e.g., 50,000 byte photo → 50,016 byte ciphertext                 │
  │                                                                     │
  ├─────────────────────────────────────────────────────────────────────┤
  │                                                                     │
  │  OPERATION 6: Export client public key  [line 72]                   │
  │  ───────────────────────────────────────                            │
  │  crypto.subtle.exportKey('jwk', clientKeyPair.publicKey)            │
  │  → JsonWebKey {                                                     │
  │      kty: "EC", crv: "P-256",                                      │
  │      x: "K34V...", y: "a8G+...",                                   │
  │      key_ops: [], ext: true                                         │
  │    }                                                                │
  │                                                                     │
  │  The public key is safe to export and transmit.                     │
  │  The private key stays in the CryptoKey object and is NEVER         │
  │  exported — it's garbage collected after this function returns.     │
  │                                                                     │
  └─────────────────────────────────────────────────────────────────────┘
```

---

## 4.5 Phase 4: Upload (HTTP Round-Trip)

### Frontend constructs FormData

```
apiService.ts:31-35

  const formData = new FormData();
  formData.append('sessionId', sessionId);                       // text field
  formData.append('clientPublicKey', JSON.stringify(clientPublicKey)); // JSON text
  formData.append('iv', iv);                                     // base64 text
  formData.append('encryptedPhoto',                              // binary file
    new Blob([ciphertext], { type: 'application/octet-stream' }),
    'photo.enc'
  );

  The Blob wraps the Uint8Array as a file-like object.
  The filename 'photo.enc' is cosmetic — server ignores it.
```

### Backend receives and parses

```
PhotoUploadController.java:31-46

  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<PhotoUploadResponse> uploadPhoto(
      @RequestParam("sessionId") String sessionId,
      @RequestParam("clientPublicKey") String clientPublicKeyJson,     // ①
      @RequestParam("iv") String ivBase64,                             // ②
      @RequestParam("encryptedPhoto") MultipartFile encryptedPhoto     // ③
  ) throws IOException {

      Map<String, Object> clientPublicKeyJwk = objectMapper.readValue(  // ①
          clientPublicKeyJson, new TypeReference<>() {});

      byte[] iv = Base64.getDecoder().decode(ivBase64);                 // ②
      byte[] ciphertext = encryptedPhoto.getBytes();                    // ③

      String photoId = photoUploadService.processUpload(                // ④
          sessionId, clientPublicKeyJwk, iv, ciphertext);

      return ResponseEntity.ok(new PhotoUploadResponse(photoId, "encrypted"));
  }

  ① clientPublicKey arrives as a JSON string. Jackson ObjectMapper
     parses it into Map<String, Object>. Extra fields (key_ops, ext)
     are present but harmlessly ignored by JwkUtil.

  ② iv arrives as standard base64 (not base64url). 16 characters → 12 bytes.

  ③ encryptedPhoto arrives as a MultipartFile (Spring's abstraction).
     .getBytes() loads the full binary into a byte[].

  ④ Delegates everything to PhotoUploadService.processUpload().
```

---

## 4.6 Phase 5: Server-Side Decryption & Re-Encryption

```
PhotoUploadService.processUpload() [line 27-49]

  Step A: Retrieve and consume server key pair
  ─────────────────────────────────────────────
  KeyPair serverKeyPair = sessionKeyStore.getAndRemove(sessionId)
      .orElseThrow(() -> new CryptoException("Session not found..."));

  SessionKeyStore.getAndRemove() [line 37-46]:
    SessionEntry entry = store.remove(sessionId);  // ATOMIC: remove + return
    if (entry == null) return Optional.empty();     // never existed
    if (!Instant.now().isBefore(entry.createdAt().plus(ttl)))
        return Optional.empty();                    // expired (TTL exceeded)
    return Optional.of(entry.keyPair());

  After this call, the session is GONE from the store.
  Any subsequent request with the same sessionId → "not found" → 400.


  Step B: Reconstruct client public key from JWK
  ──────────────────────────────────────────────
  ECPublicKey clientPublicKey = JwkUtil.jwkToEcPublicKey(clientPublicKeyJwk);

  JwkUtil.jwkToEcPublicKey() [line 38-61]:
    1. Validate crv == "P-256"
    2. Base64url decode x → byte[32] → BigInteger(1, bytes)
    3. Base64url decode y → byte[32] → BigInteger(1, bytes)
    4. ECPoint(xBigInt, yBigInt)
    5. AlgorithmParameters("EC").init(ECGenParameterSpec("secp256r1"))
       → ECParameterSpec (curve parameters)
    6. KeyFactory("EC").generatePublic(ECPublicKeySpec(point, ecSpec))
       → ECPublicKey


  Step C: ECDH + HKDF → derive the same AES key
  ──────────────────────────────────────────────
  byte[] derivedKey = keyExchangeService.deriveSharedKey(
      serverKeyPair.getPrivate(), clientPublicKey, sessionId);

  KeyExchangeService.deriveSharedKey() [line 37-52]:
    1. KeyAgreement ka = KeyAgreement.getInstance("ECDH")
    2. ka.init(serverPrivateKey)
    3. ka.doPhase(clientPublicKey, true)
    4. byte[] sharedSecret = ka.generateSecret()   // 32 bytes — SAME as client!
    5. byte[] salt = sessionId.getBytes(UTF_8)
    6. byte[] info = "photo-enc-v1".getBytes(UTF_8)
    7. return hkdfSha256(sharedSecret, salt, info, 32)  // → 32-byte AES key

  The ECDH math guarantees:
    server: serverPrivate × clientPublic = (b) × (a×G) = (ab)×G
    client: clientPrivate × serverPublic = (a) × (b×G) = (ab)×G
    → Same point → same x-coordinate → same HKDF input → same AES key


  Step D: Decrypt the client-encrypted photo
  ──────────────────────────────────────────
  byte[] plainPhoto = keyExchangeService.decryptClientPhoto(derivedKey, iv, ciphertext);

  KeyExchangeService.decryptClientPhoto() [line 54-68]:
    1. Validate iv.length == 12
    2. Cipher.getInstance("AES/GCM/NoPadding")
    3. cipher.init(DECRYPT_MODE, SecretKeySpec(derivedKey, "AES"),
                   GCMParameterSpec(128, iv))
    4. cipher.doFinal(ciphertext)
       - Internally: verify GCM auth tag (last 16 bytes)
       - If tag mismatch → AEADBadTagException → CryptoException → 400
       - If valid → return decrypted plaintext bytes

  Memory at this point: plainPhoto = original JPEG bytes


  Step E: Re-encrypt with master key for storage
  ──────────────────────────────────────────────
  byte[] storedEncrypted = photoEncryptionService.encrypt(plainPhoto);

  PhotoEncryptionService.encrypt() [line 33-51]:
    1. Generate random 12-byte IV
    2. AES-GCM encrypt with master key
    3. Assemble: [0x01 version][12B IV][ciphertext + 16B tag]
    4. Return the assembled blob

  This uses the MASTER KEY from application.yml — a long-lived key
  for at-rest storage. Different key, different purpose.


  Step F: Generate photo ID and return
  ─────────────────────────────────────
  String photoId = UUID.randomUUID().toString();
  return photoId;

  In production, you'd persist storedEncrypted to object storage
  keyed by photoId before returning.
```

---

## 4.7 Memory Lifecycle of Sensitive Data

```
Timeline of what exists where:

  t=0     Browser: photoBytes (plaintext JPEG) in Uint8Array
  t=1     Browser: aesKey (CryptoKey, non-extractable)
  t=2     Browser: ciphertext (encrypted) + iv (12 bytes)
          Browser: photoBytes still in memory (GC eligible)
  t=3     Wire:    ciphertext + iv + clientPublicKey + sessionId
          Browser: CryptoKey objects GC eligible
  t=4     Server:  ciphertext + iv in byte[] arrays
  t=5     Server:  plainPhoto in byte[] (after ECDH decrypt)
  t=6     Server:  storedEncrypted in byte[] (master-key encrypted)
          Server:  plainPhoto GC eligible
  t=7     Server:  storedEncrypted persisted to storage
          Server:  all byte[] arrays GC eligible

  Sensitive data lifetimes:
  ┌──────────────────────────────────────────────────┐
  │ plaintext JPEG:  browser memory (t=0→t=3)        │
  │                  server memory  (t=5→t=6)        │
  │ ECDH private:   browser CryptoKey (t=1→t=3)     │
  │                  server memory (t=0→t=5)         │
  │ Derived AES key: browser CryptoKey (t=1→t=3)     │
  │                  server byte[] (t=5→t=6)         │
  │ Session entry:   server HashMap (t=0→t=5, then   │
  │                  atomically removed)              │
  └──────────────────────────────────────────────────┘

  All sensitive data is either:
  - In non-extractable CryptoKey objects (browser)
  - In short-lived byte[] arrays (server, GC eligible immediately)
  - Atomically deleted from SessionKeyStore on use
```

---

## 4.8 Error Paths

```
Where things can go wrong and what happens:

  ┌─ Session Creation ─────────────────────────────────────────┐
  │ store.size() >= maxActive                                  │
  │ → IllegalStateException("Maximum active sessions...")      │
  │ → GlobalExceptionHandler → 429 TOO_MANY_REQUESTS          │
  └────────────────────────────────────────────────────────────┘

  ┌─ Photo Upload ─────────────────────────────────────────────┐
  │ getAndRemove returns empty (expired or not found)          │
  │ → CryptoException("Session not found or expired")          │
  │ → GlobalExceptionHandler → 400 BAD_REQUEST                 │
  │                                                            │
  │ JWK has wrong curve (crv != "P-256")                       │
  │ → CryptoException("Unsupported curve: ...")                │
  │ → 400 BAD_REQUEST                                          │
  │                                                            │
  │ IV length != 12                                            │
  │ → CryptoException("IV must be 12 bytes, got ...")          │
  │ → 400 BAD_REQUEST                                          │
  │                                                            │
  │ Ciphertext tampered (GCM tag mismatch)                     │
  │ → AEADBadTagException                                      │
  │ → CryptoException("AES-GCM decryption failed — tampered")  │
  │ → 400 BAD_REQUEST                                          │
  │                                                            │
  │ Replay attempt (same sessionId used twice)                 │
  │ → getAndRemove returns empty (already consumed)            │
  │ → CryptoException("Session not found or expired")          │
  │ → 400 BAD_REQUEST                                          │
  └────────────────────────────────────────────────────────────┘

  ┌─ Frontend Error Handling ──────────────────────────────────┐
  │ useSecurePhotoCapture.ts:51-53                             │
  │ Any thrown error → caught by try/catch                     │
  │ → setError(message) → setStatus('error')                   │
  │ → UI shows red error text                                  │
  └────────────────────────────────────────────────────────────┘
```

**Next:** [05 — Backend Implementation Details](./05-backend-implementation.md)
