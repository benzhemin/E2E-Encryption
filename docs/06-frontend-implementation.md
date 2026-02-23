# 06 — Frontend Implementation Details

Line-by-line walkthrough of every TypeScript file in the React frontend.

---

## 6.1 cryptoService.ts — The Web Crypto Pipeline

**File:** `frontend/src/services/cryptoService.ts`

This file contains zero HTTP logic — pure cryptography using the browser's native Web Crypto API (`crypto.subtle`).

### Type Definitions (lines 1-12)

```typescript
export interface EncryptionResult {
  iv: string;               // base64 encoded (standard, NOT base64url)
  ciphertext: Uint8Array;   // AES-GCM output (ciphertext + 16-byte tag)
  clientPublicKey: JsonWebKey; // client's ECDH public key for server
}

interface ServerPublicKey {
  kty: string;  // "EC"
  crv: string;  // "P-256"
  x: string;    // base64url (32 bytes → 43 chars)
  y: string;    // base64url (32 bytes → 43 chars)
}
```

`JsonWebKey` is a built-in TypeScript type from `lib.dom.d.ts` — part of the Web Crypto API type definitions.

### The HKDF Info Constant (line 14)

```typescript
const HKDF_INFO = new TextEncoder().encode('photo-enc-v1');
```

Pre-encoded as bytes because `deriveKey` expects `BufferSource` for the `info` parameter. `TextEncoder` always produces UTF-8, matching the server's `"photo-enc-v1".getBytes(StandardCharsets.UTF_8)`.

### encryptForUpload() — The Complete Pipeline (lines 16-78)

**Step 1: Generate Client ECDH Key Pair (lines 22-26)**

```typescript
const clientKeyPair = await crypto.subtle.generateKey(
  { name: 'ECDH', namedCurve: 'P-256' },
  true,            // extractable
  ['deriveBits']   // key usages
);
```

- `extractable: true` — we need to export the **public** key as JWK later. Setting `true` on `generateKey` makes both keys extractable. The private key's extractability doesn't matter here since we never export it.
- `['deriveBits']` — tells the browser this key pair will be used for `deriveBits()`. Web Crypto enforces usage constraints — if we didn't list this, the `deriveBits` call would fail.
- Returns a `CryptoKeyPair` — an object with `.publicKey` and `.privateKey`, both as opaque `CryptoKey` handles.

**Step 2: Import Server's Public Key (lines 29-35)**

```typescript
const serverPublicKey = await crypto.subtle.importKey(
  'jwk',
  { ...serverPublicKeyJwk, key_ops: [] },
  { name: 'ECDH', namedCurve: 'P-256' },
  false,   // non-extractable
  []       // no usages needed (it's the remote party's key)
);
```

- `{ ...serverPublicKeyJwk, key_ops: [] }` — the spread adds/overrides `key_ops` to an empty array. Web Crypto validates that JWK's `key_ops` field matches the `usages` parameter. Since we pass `usages: []`, the `key_ops` must also be empty (or absent). The server's JWK doesn't include `key_ops`, so this spread ensures compatibility.
- `false` for extractable — we only need this key for the `deriveBits` operation, not for export.
- `[]` for usages — a public key used as the "other party" in ECDH needs no usages. It's passed as a parameter to `deriveBits`, not used directly.

**Step 3: ECDH deriveBits (lines 38-42)**

```typescript
const sharedBits = await crypto.subtle.deriveBits(
  { name: 'ECDH', public: serverPublicKey },
  clientKeyPair.privateKey,
  256  // bits
);
```

- This performs the EC point multiplication: `clientPrivate × serverPublic`
- The result is the x-coordinate of the shared point, as a 256-bit (32-byte) `ArrayBuffer`
- The `public` parameter specifies whose public key to use (the other party's)
- The second parameter is our private key (the calling party's)

**Step 4a: Import Shared Secret as HKDF Material (lines 45-51)**

```typescript
const hkdfKey = await crypto.subtle.importKey(
  'raw',
  sharedBits,
  'HKDF',
  false,
  ['deriveKey']
);
```

Web Crypto requires this intermediate step. You can't pass raw bytes directly to `deriveKey` — they must be wrapped as a `CryptoKey` of algorithm type `'HKDF'`. This wrapping doesn't transform the data; it just satisfies the API's type system.

**Step 4b: HKDF → AES-256-GCM Key (lines 55-61)**

```typescript
const salt = new TextEncoder().encode(sessionId);
const aesKey = await crypto.subtle.deriveKey(
  { name: 'HKDF', hash: 'SHA-256', salt, info: HKDF_INFO },
  hkdfKey,
  { name: 'AES-GCM', length: 256 },
  false,        // non-extractable!
  ['encrypt']
);
```

- `hash: 'SHA-256'` — the hash function for HKDF's HMAC operations
- `salt` — sessionId encoded as UTF-8 bytes (MUST match server exactly)
- `info: HKDF_INFO` — `"photo-enc-v1"` as UTF-8 bytes (MUST match server exactly)
- Output: `{ name: 'AES-GCM', length: 256 }` — produces an AES-256 key
- `false` (non-extractable) — **critical for security**. The AES key exists only inside the browser's crypto engine. JavaScript cannot call `exportKey()` on it. Even with DevTools open, the raw key bytes are inaccessible.
- `['encrypt']` — the key can only be used for `encrypt()`, not `decrypt()`

**Step 5: AES-256-GCM Encryption (lines 64-69)**

```typescript
const iv = crypto.getRandomValues(new Uint8Array(12));
const ciphertext = await crypto.subtle.encrypt(
  { name: 'AES-GCM', iv },
  aesKey,
  photoData
);
```

- `crypto.getRandomValues()` — fills with cryptographically random bytes from the OS CSPRNG
- 12 bytes (96 bits) is the optimal IV length for GCM
- `encrypt()` returns an `ArrayBuffer` containing ciphertext + 16-byte auth tag (appended automatically)
- No AAD (Additional Authenticated Data) is used

**Step 6: Export Client Public Key (line 72)**

```typescript
const clientPublicKey = await crypto.subtle.exportKey('jwk', clientKeyPair.publicKey);
```

Produces a `JsonWebKey` object like:
```json
{
  "kty": "EC", "crv": "P-256",
  "x": "K34V...", "y": "a8G+...",
  "key_ops": [], "ext": true
}
```

The server only reads `crv`, `x`, `y` — the extra fields are harmlessly ignored.

### uint8ToBase64() Helper (lines 81-87)

```typescript
function uint8ToBase64(bytes: Uint8Array): string {
  let binary = '';
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}
```

Converts a `Uint8Array` to standard base64 (NOT base64url). This is used for the IV encoding. We iterate byte-by-byte and build a binary string, then use the browser's built-in `btoa()`.

**Note:** This is standard base64 with `+`, `/`, `=`. The IV uses standard base64 because the server decodes with `Base64.getDecoder()` (standard). The JWK coordinates use base64url (different encoder) — this distinction is important.

---

## 6.2 apiService.ts — HTTP Client

**File:** `frontend/src/services/apiService.ts`

Pure HTTP — no crypto logic.

### createSession() (lines 16-22)

```typescript
export async function createSession(): Promise<SessionResponse> {
  const res = await fetch('/api/crypto/sessions', { method: 'POST' });
  if (!res.ok) {
    const err = await res.json().catch(() => null);
    throw new Error(err?.message ?? `Session creation failed (${res.status})`);
  }
  return res.json();
}
```

- Relative URL `/api/crypto/sessions` — in dev, Vite's proxy forwards this to `http://localhost:8080`. In production, the same-origin API server handles it.
- Error handling: tries to parse the error response body for a message. Falls back to the HTTP status code if parsing fails.

### uploadEncryptedPhoto() (lines 25-43)

```typescript
export async function uploadEncryptedPhoto(
  sessionId: string,
  clientPublicKey: JsonWebKey,
  iv: string,
  ciphertext: Uint8Array
): Promise<UploadResponse> {
  const formData = new FormData();
  formData.append('sessionId', sessionId);
  formData.append('clientPublicKey', JSON.stringify(clientPublicKey));
  formData.append('iv', iv);
  formData.append('encryptedPhoto',
    new Blob([ciphertext], { type: 'application/octet-stream' }),
    'photo.enc');

  const res = await fetch('/api/photos', { method: 'POST', body: formData });
  // ... error handling ...
  return res.json();
}
```

- `FormData` — the browser constructs a `multipart/form-data` request automatically. No need to set `Content-Type` — the browser adds it with the boundary string.
- `JSON.stringify(clientPublicKey)` — serializes the JWK object to a JSON string for the text form field.
- `new Blob([ciphertext])` — wraps the `Uint8Array` as a file-like object. The `'photo.enc'` filename is cosmetic.
- **No `Content-Type` header is set manually** — setting it would override the browser's auto-generated boundary, breaking multipart parsing.

---

## 6.3 useSecurePhotoCapture — React Lifecycle Hook

**File:** `frontend/src/hooks/useSecurePhotoCapture.ts`

This hook orchestrates the entire flow and manages React state.

### State Machine (line 5)

```typescript
export type CaptureStatus = 'idle' | 'encrypting' | 'uploading' | 'success' | 'error';
```

```
State transitions:

  idle ──(button click)──► encrypting ──(encrypt done)──► uploading ──(upload done)──► success
    ▲                          │                              │
    │                          └──────────(error)─────────────┘──► error
    │                                                                  │
    └──────────────────────(next capture)──────────────────────────────┘
```

### captureAndUpload() (lines 19-55)

```typescript
const captureAndUpload = useCallback(async (photoDataUrl: string) => {
  try {
    setStatus('encrypting');
    setError(null);
    setPhotoId(null);

    // 1. Convert data URL to binary
    const response = await fetch(photoDataUrl);
    const photoBlob = await response.blob();
    const photoBytes = new Uint8Array(await photoBlob.arrayBuffer());

    // 2. Create ECDH session (HTTP call #1)
    const session = await createSession();

    // 3. Encrypt photo (all Web Crypto operations)
    const encrypted = await encryptForUpload(
      session.serverPublicKey,
      session.sessionId,
      photoBytes
    );

    // 4. Upload encrypted photo (HTTP call #2)
    setStatus('uploading');
    const result = await uploadEncryptedPhoto(
      session.sessionId,
      encrypted.clientPublicKey,
      encrypted.iv,
      encrypted.ciphertext
    );

    setPhotoId(result.photoId);
    setStatus('success');
  } catch (err) {
    setError(err instanceof Error ? err.message : 'Unknown error');
    setStatus('error');
  }
}, []);
```

**Why `useCallback` with empty deps `[]`?** The function closes over `setStatus`, `setError`, `setPhotoId` — React state setters are stable references (they never change between renders). So the callback never needs to be recreated. This prevents unnecessary re-renders of `PhotoCapture` which receives this function as a dependency.

**Error handling:** The entire flow is wrapped in try/catch. Any error from session creation, encryption, or upload is caught and surfaces as a user-visible error message.

---

## 6.4 PhotoCapture.tsx — UI Component

**File:** `frontend/src/components/PhotoCapture.tsx`

### Webcam Integration (lines 29-35)

```tsx
<Webcam
  ref={webcamRef}
  audio={false}
  screenshotFormat="image/jpeg"
  videoConstraints={videoConstraints}
/>
```

`react-webcam` provides a `getScreenshot()` method that captures the current video frame as a JPEG data URL. The `ref` gives us access to this method.

### Capture Flow (lines 15-20)

```tsx
const handleCapture = useCallback(() => {
  const imageSrc = webcamRef.current?.getScreenshot();
  if (imageSrc) {
    captureAndUpload(imageSrc);
  }
}, [captureAndUpload]);
```

`getScreenshot()` returns `null` if the webcam isn't ready. The `if` guard prevents passing null to the encryption pipeline.

### Button State (lines 38-49)

```tsx
<button
  onClick={handleCapture}
  disabled={status === 'encrypting' || status === 'uploading'}
>
  {status === 'encrypting' ? 'Encrypting...' :
   status === 'uploading' ? 'Uploading...' : 'Capture & Encrypt'}
</button>
```

The button is disabled during crypto operations and upload — preventing double-submission. The label updates to show progress.

---

## 6.5 Vite Configuration

**File:** `frontend/vite.config.ts`

```typescript
export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
})
```

**Dev proxy:** During development, the React dev server runs on port 5173. API calls to `/api/*` are proxied to the Spring Boot server on port 8080. This avoids CORS issues during development (same-origin from the browser's perspective).

**In production:** You'd either:
- Serve the built React assets from Spring Boot (no proxy needed)
- Use nginx/Caddy to reverse-proxy both the frontend and `/api/*` to the backend

**Next:** [07 — HKDF Deep Dive](./07-hkdf-deep-dive.md)
