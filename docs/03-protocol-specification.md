# 03 — Protocol Specification

The exact wire protocol: endpoints, request/response schemas, error codes, and timing constraints.

---

## 3.1 API Endpoints

### Endpoint 1: Create Session

```
POST /api/crypto/sessions
Content-Type: (none — empty body)
```

**Purpose:** Server generates an ECDH key pair, stores it in memory, returns the public key.

**Response 200:**
```json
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

**Response 429 (Too Many Active Sessions):**
```json
{
  "error": "TOO_MANY_REQUESTS",
  "message": "Maximum active sessions reached (1000)",
  "timestamp": "2026-02-19T10:30:00Z"
}
```

**Field details:**

| Field | Type | Description |
|-------|------|-------------|
| `sessionId` | string (UUID v4) | Identifies this key exchange session. Used as HKDF salt. |
| `serverPublicKey.kty` | string | Always `"EC"` (Elliptic Curve) |
| `serverPublicKey.crv` | string | Always `"P-256"` (secp256r1) |
| `serverPublicKey.x` | string (base64url, no pad) | x-coordinate of EC point, 32 bytes → 43 chars |
| `serverPublicKey.y` | string (base64url, no pad) | y-coordinate of EC point, 32 bytes → 43 chars |

---

### Endpoint 2: Upload Encrypted Photo

```
POST /api/photos
Content-Type: multipart/form-data
```

**Request parts:**

| Part Name | Type | Description |
|-----------|------|-------------|
| `sessionId` | text | The UUID from the session creation response |
| `clientPublicKey` | text (JSON) | Client's ECDH public key as JWK JSON string |
| `iv` | text (base64) | 12-byte initialization vector, standard base64 encoded (16 chars) |
| `encryptedPhoto` | file (binary) | AES-256-GCM ciphertext + 16-byte auth tag |

**Example `clientPublicKey` value (as form-data text field):**
```json
{"kty":"EC","crv":"P-256","x":"K34V...","y":"a8G+...","key_ops":[],"ext":true}
```

Note: Web Crypto's `exportKey('jwk')` includes extra fields (`key_ops`, `ext`). The server ignores these — only `crv`, `x`, and `y` are used.

**Response 200:**
```json
{
  "photoId": "7f3a2b1c-d4e5-6789-abcd-0123456789ab",
  "status": "encrypted"
}
```

**Response 400 (Crypto Error):**
```json
{
  "error": "BAD_REQUEST",
  "message": "Session not found or expired: a1b2c3d4-...",
  "timestamp": "2026-02-19T10:30:05Z"
}
```

Possible 400 messages:
- `"Session not found or expired: <sessionId>"` — session consumed, expired, or never existed
- `"Unsupported curve: <crv>"` — client sent a non-P-256 key
- `"IV must be 12 bytes, got <n>"` — wrong IV length
- `"AES-GCM decryption failed — data may be tampered"` — tag verification failed
- `"Failed to parse JWK to ECPublicKey"` — malformed JWK

---

## 3.2 Wire Format Details

### Multipart Request Layout

```
POST /api/photos HTTP/1.1
Content-Type: multipart/form-data; boundary=----WebKitFormBoundarySAMPLE

------WebKitFormBoundarySAMPLE
Content-Disposition: form-data; name="sessionId"

a1b2c3d4-e5f6-7890-abcd-ef1234567890
------WebKitFormBoundarySAMPLE
Content-Disposition: form-data; name="clientPublicKey"

{"kty":"EC","crv":"P-256","x":"K34V...","y":"a8G+...","key_ops":[],"ext":true}
------WebKitFormBoundarySAMPLE
Content-Disposition: form-data; name="iv"

GisbPE1eb3p4i5ytvs8=
------WebKitFormBoundarySAMPLE
Content-Disposition: form-data; name="encryptedPhoto"; filename="photo.enc"
Content-Type: application/octet-stream

<binary ciphertext bytes>
------WebKitFormBoundarySAMPLE--
```

### Ciphertext Structure

```
The encryptedPhoto binary contains:

  ┌──────────────────────────────────────┬──────────────────────┐
  │ encrypted photo bytes                │ GCM authentication   │
  │ (same length as original JPEG)       │ tag (16 bytes)       │
  └──────────────────────────────────────┴──────────────────────┘
  │◄─────── ciphertext.length ─────────────────────────────────►│

  Total size = original photo size + 16 bytes

  The auth tag is NOT sent separately — AES-GCM (both Web Crypto
  and Java) appends it to the ciphertext automatically.
```

### IV Encoding

```
Client:
  iv = crypto.getRandomValues(new Uint8Array(12))  // 12 random bytes
  ivBase64 = btoa(String.fromCharCode(...iv))       // standard base64

Server:
  byte[] iv = Base64.getDecoder().decode(ivBase64)  // standard base64 (NOT base64url)

Note: The IV uses standard base64 (with +, /, =), NOT base64url.
This differs from the JWK coordinates which use base64url.
```

---

## 3.3 JWK Public Key Format

Both sides exchange public keys as JWK objects. The minimal required fields:

```
┌──────────────────────────────────────────────────────────────┐
│  Required fields (server → client and client → server):      │
│                                                              │
│  {                                                           │
│    "kty": "EC",          // MUST be "EC"                    │
│    "crv": "P-256",       // MUST be "P-256"                 │
│    "x": "<base64url>",   // 32 bytes → 43 base64url chars  │
│    "y": "<base64url>"    // 32 bytes → 43 base64url chars  │
│  }                                                           │
│                                                              │
│  Additional fields (Web Crypto may include):                 │
│  {                                                           │
│    "key_ops": [],        // ignored by server                │
│    "ext": true           // ignored by server                │
│  }                                                           │
│                                                              │
│  base64url encoding rules:                                   │
│    '+' → '-'                                                │
│    '/' → '_'                                                │
│    No '=' padding                                           │
└──────────────────────────────────────────────────────────────┘
```

---

## 3.4 HKDF Parameter Contract

Both client and server MUST use identical parameters:

```
┌────────────────┬──────────────────────────────────────────┐
│ Parameter      │ Value                                    │
├────────────────┼──────────────────────────────────────────┤
│ Algorithm      │ HKDF                                     │
│ Hash           │ SHA-256                                  │
│ IKM            │ Raw ECDH shared secret (32 bytes)        │
│ Salt           │ sessionId string encoded as UTF-8 bytes  │
│ Info           │ "photo-enc-v1" encoded as UTF-8 bytes    │
│ Output Length  │ 256 bits (32 bytes)                      │
└────────────────┴──────────────────────────────────────────┘

If ANY parameter differs between client and server,
the derived keys will NOT match and decryption will fail
with a GCM authentication error.
```

---

## 3.5 AES-GCM Parameter Contract

```
┌────────────────┬──────────────────────────────────────────┐
│ Parameter      │ Value                                    │
├────────────────┼──────────────────────────────────────────┤
│ Algorithm      │ AES-GCM (AES/GCM/NoPadding in Java)     │
│ Key Length     │ 256 bits (32 bytes)                      │
│ IV Length      │ 96 bits (12 bytes)                       │
│ Tag Length     │ 128 bits (16 bytes)                      │
│ AAD            │ None (empty)                             │
│ Padding        │ None (GCM is a stream mode)              │
└────────────────┴──────────────────────────────────────────┘
```

---

## 3.6 Timing Constraints

```
Session Lifecycle:

  t=0       POST /api/crypto/sessions → sessionId created
            ┃
            ┃  ← Client has up to 5 minutes (configurable) to upload
            ┃
  t<5min    POST /api/photos → session consumed (deleted)
            ┃
            ┃  ← Second upload with same sessionId → 400 (already consumed)
            ┃
  t=5min    Session auto-expires (if not yet consumed)
            ┃
  t=every   @Scheduled purge runs every 60 seconds, removes expired entries
  60sec

  Configurable via application.yml:
    crypto.session.ttl-minutes: 5        (default)
    crypto.session.max-active: 1000      (default)
```

---

## 3.7 Error Code Reference

| HTTP Status | Error Code | Trigger | Description |
|------------|------------|---------|-------------|
| 400 | `BAD_REQUEST` | `CryptoException` | Any cryptographic failure: expired session, bad JWK, tampered ciphertext, wrong IV length |
| 429 | `TOO_MANY_REQUESTS` | `IllegalStateException` | SessionKeyStore has reached `max-active` capacity |
| 413 | (Spring default) | Multipart limit | File exceeds `spring.servlet.multipart.max-file-size` (10MB) |

All error responses follow the same shape:
```json
{
  "error": "BAD_REQUEST",
  "message": "Human-readable description",
  "timestamp": "2026-02-19T10:30:00.000Z"
}
```

**Next:** [04 — Frontend-Backend Calling Sequence](./04-calling-sequence.md) — step-by-step trace of every operation.
