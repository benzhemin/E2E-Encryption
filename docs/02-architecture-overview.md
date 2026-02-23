# 02 — Architecture Overview

How the cryptographic concepts map to system components, project structure, and data flow boundaries.

---

## 2.1 Two-Layer Encryption Model

This system uses **two distinct encryption layers** for different purposes:

```
┌──────────────────────────────────────────────────────────────────┐
│                                                                   │
│  LAYER 1: TRANSPORT ENCRYPTION (ECDH + AES-256-GCM)             │
│  ─────────────────────────────────────────────────────           │
│  Purpose:  Protect photo in transit from browser to server        │
│  Key:      Ephemeral, derived per-session via ECDH + HKDF        │
│  Lifetime: Exists only during the upload; discarded immediately   │
│  Where:    Browser encrypts → Server decrypts                    │
│                                                                   │
│  LAYER 2: AT-REST ENCRYPTION (Master Key + AES-256-GCM)         │
│  ────────────────────────────────────────────────────            │
│  Purpose:  Protect photo while stored on disk/database            │
│  Key:      Long-lived master key from config/environment          │
│  Lifetime: Persists across server restarts                        │
│  Where:    Server encrypts → Server decrypts (when needed)        │
│                                                                   │
│  TRANSITION POINT (server memory, briefly):                       │
│  ──────────────────────────────────────────                      │
│  Layer 1 decrypt → plaintext photo → Layer 2 encrypt              │
│  The plaintext exists in server memory for microseconds.          │
│                                                                   │
└──────────────────────────────────────────────────────────────────┘
```

### Why Two Layers?

| Question | Answer |
|----------|--------|
| Why not just HTTPS? | HTTPS protects the transport but the server-side proxy/load balancer sees plaintext. ECDH adds application-layer encryption. |
| Why not just ECDH for storage? | ECDH keys are ephemeral — they're gone after the session. You need a persistent key for data you want to read later. |
| Why not just the master key for transport? | The master key would need to be in the browser JS bundle — visible to anyone with DevTools. |

---

## 2.2 System Boundaries

```
┌─────────────────────────────────────────────────────────────────────────┐
│ BROWSER (React + Web Crypto)                                            │
│                                                                         │
│  ┌──────────┐    ┌───────────────┐    ┌──────────────┐                 │
│  │ Webcam   │───►│ PhotoCapture  │───►│ useSecure    │                 │
│  │ (camera) │    │ (.tsx)        │    │ PhotoCapture │                 │
│  └──────────┘    └───────────────┘    │ (hook)       │                 │
│                                       └──────┬───────┘                 │
│                                              │                          │
│                    ┌─────────────────────────┤                          │
│                    ▼                         ▼                          │
│             ┌──────────────┐         ┌──────────────┐                  │
│             │ apiService   │         │ cryptoService │                  │
│             │ (HTTP calls) │         │ (Web Crypto)  │                  │
│             └──────┬───────┘         └──────────────┘                  │
│                    │                                                    │
└────────────────────┼────────────────────────────────────────────────────┘
                     │ HTTP (via Vite proxy in dev, nginx in prod)
                     │
┌────────────────────┼────────────────────────────────────────────────────┐
│ SERVER (Spring Boot)│                                                    │
│                    ▼                                                    │
│  ┌──────────────────────────┐    ┌──────────────────────────┐          │
│  │ KeyExchangeController    │    │ PhotoUploadController    │          │
│  │ POST /api/crypto/sessions│    │ POST /api/photos         │          │
│  └──────────┬───────────────┘    └──────────┬───────────────┘          │
│             │                               │                          │
│             ▼                               ▼                          │
│  ┌──────────────────┐            ┌──────────────────────┐              │
│  │ KeyExchangeService│◄──────────│ PhotoUploadService   │              │
│  │ (ECDH + HKDF)    │           │ (orchestration)      │              │
│  └──────────────────┘            └──────────┬───────────┘              │
│                                             │                          │
│  ┌──────────────────┐            ┌──────────▼───────────┐              │
│  │ SessionKeyStore   │◄──────────│ PhotoEncryptionSvc   │              │
│  │ (in-memory store) │           │ (master-key encrypt) │              │
│  └──────────────────┘            └──────────────────────┘              │
│                                                                         │
│  ┌──────────────────┐    ┌──────────────────┐    ┌─────────────┐      │
│  │ JwkUtil          │    │ CryptoProperties │    │ WebConfig   │      │
│  │ (key conversion) │    │ (config binding) │    │ (CORS)      │      │
│  └──────────────────┘    └──────────────────┘    └─────────────┘      │
│                                                                         │
│  ┌─────────────────────────┐                                           │
│  │ GlobalExceptionHandler  │                                           │
│  │ (error → HTTP status)   │                                           │
│  └─────────────────────────┘                                           │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 2.3 Project Structure

```
photo-encryption-service/
├── build.gradle                          # Spring Boot 3.4.3, Java 17
├── settings.gradle                       # Project name
├── src/
│   ├── main/
│   │   ├── java/com/example/crypto/
│   │   │   ├── CryptoApplication.java    # @SpringBootApplication + @EnableScheduling
│   │   │   ├── config/
│   │   │   │   ├── CryptoProperties.java # crypto.master-key + crypto.session.*
│   │   │   │   └── WebConfig.java        # CORS configuration
│   │   │   ├── controller/
│   │   │   │   ├── KeyExchangeController.java   # POST /api/crypto/sessions
│   │   │   │   ├── PhotoUploadController.java    # POST /api/photos
│   │   │   │   └── GlobalExceptionHandler.java   # Exception → HTTP mapping
│   │   │   ├── dto/
│   │   │   │   ├── KeyExchangeResponse.java      # record(sessionId, serverPublicKey)
│   │   │   │   ├── PhotoUploadResponse.java       # record(photoId, status)
│   │   │   │   └── ErrorResponse.java             # record(error, message, timestamp)
│   │   │   ├── exception/
│   │   │   │   └── CryptoException.java           # RuntimeException subclass
│   │   │   ├── service/
│   │   │   │   ├── KeyExchangeService.java        # ECDH keygen + HKDF + AES-GCM decrypt
│   │   │   │   ├── SessionKeyStore.java           # In-memory session storage (TTL, single-use)
│   │   │   │   ├── PhotoUploadService.java        # Orchestrates decrypt → re-encrypt
│   │   │   │   └── PhotoEncryptionService.java    # Master-key AES-GCM (pre-existing)
│   │   │   └── util/
│   │   │       └── JwkUtil.java                   # ECPublicKey ↔ JWK map conversion
│   │   └── resources/
│   │       └── application.yml                    # Config: master-key, session, multipart, CORS
│   └── test/
│       └── java/com/example/crypto/
│           ├── service/
│           │   ├── PhotoEncryptionServiceTest.java # Pre-existing (9 tests)
│           │   ├── KeyExchangeServiceTest.java     # ECDH roundtrip, tamper, IV validation
│           │   └── SessionKeyStoreTest.java        # Single-use, TTL, max-active
│           ├── util/
│           │   └── JwkUtilTest.java               # JWK ↔ ECPublicKey roundtrip
│           └── integration/
│               └── FullFlowIntegrationTest.java   # End-to-end @SpringBootTest
│
├── frontend/
│   ├── package.json              # React 19, react-webcam, Vite 6, TypeScript
│   ├── tsconfig.json             # Strict TS config
│   ├── vite.config.ts            # Dev proxy /api → localhost:8080
│   ├── index.html                # SPA entry point
│   └── src/
│       ├── main.tsx              # React root
│       ├── App.tsx               # Renders PhotoCapture
│       ├── vite-env.d.ts         # Vite type declarations
│       ├── components/
│       │   └── PhotoCapture.tsx  # Webcam + capture button + status
│       ├── hooks/
│       │   └── useSecurePhotoCapture.ts  # Full lifecycle: session → encrypt → upload
│       └── services/
│           ├── cryptoService.ts  # ECDH + HKDF + AES-GCM via Web Crypto
│           └── apiService.ts     # HTTP: createSession(), uploadEncryptedPhoto()
│
└── docs/                         # This documentation
```

---

## 2.4 Component Responsibilities

### Backend Services

| Component | Single Responsibility |
|-----------|----------------------|
| `KeyExchangeService` | Pure crypto: generate EC key pairs, derive shared keys (ECDH + HKDF), decrypt with derived key |
| `SessionKeyStore` | State management: store key pairs in memory, enforce TTL, enforce single-use, enforce max-active cap, purge expired entries |
| `PhotoUploadService` | Orchestration: wire together session lookup → key derivation → decrypt → re-encrypt. No crypto logic of its own. |
| `PhotoEncryptionService` | At-rest encryption: encrypt/decrypt with the long-lived master key. Pre-existing, untouched by the ECDH feature. |
| `JwkUtil` | Data format conversion: `ECPublicKey` ↔ `Map<String, String>` (JWK). Handles base64url encoding and BigInteger byte padding. |

### Backend Controllers

| Controller | Endpoint | Purpose |
|-----------|----------|---------|
| `KeyExchangeController` | `POST /api/crypto/sessions` | Generate server ECDH key pair, store in session, return public key as JWK |
| `PhotoUploadController` | `POST /api/photos` | Accept multipart upload, parse parameters, delegate to `PhotoUploadService` |
| `GlobalExceptionHandler` | (all endpoints) | Map `CryptoException` → 400, `IllegalStateException` → 429 |

### Frontend Services

| Component | Single Responsibility |
|-----------|----------------------|
| `cryptoService.ts` | Pure crypto: ECDH key generation, `deriveBits`, HKDF `deriveKey`, AES-GCM `encrypt`. No HTTP. |
| `apiService.ts` | Pure HTTP: `fetch()` calls for session creation and photo upload. No crypto. |
| `useSecurePhotoCapture` | Lifecycle orchestration: coordinates data URL → binary → create session → encrypt → upload. Manages React state (status, error, photoId). |
| `PhotoCapture.tsx` | UI: webcam feed, capture button, status display. Delegates all logic to the hook. |

---

## 2.5 Data Flow Summary

```
Photo bytes flow through these states:

  [Camera JPEG]                          In browser memory (plaintext)
       │
       ▼
  [AES-GCM ciphertext]                  In browser memory (encrypted with ECDH-derived key)
       │
       ▼ (HTTP POST multipart)
       │
  [AES-GCM ciphertext]                  On the wire / in server memory
       │
       ▼ (ECDH decrypt)
       │
  [Plaintext JPEG]                       In server memory (briefly!)
       │
       ▼ (Master key encrypt)
       │
  [Master-encrypted blob]                In storage (at rest)
       │
       │  Format: [1B version][12B IV][ciphertext + 16B GCM tag]
       │
       ▼
  [Persisted]                            Object storage / database
```

---

## 2.6 Technology Stack

| Layer | Technology | Version | Why |
|-------|-----------|---------|-----|
| Backend framework | Spring Boot | 3.4.3 | Industry standard, auto-configuration, dependency injection |
| Backend language | Java | 17 | LTS, strong crypto libraries (JCA), record types |
| Build tool | Gradle | (wrapper) | Convention over configuration |
| Crypto (server) | JCA (Java Cryptography Architecture) | Built-in | No external dependencies needed for ECDH, HKDF, AES-GCM |
| Frontend framework | React | 19 | Component model, hooks for state management |
| Frontend language | TypeScript | 5.7 | Type safety for complex crypto data structures |
| Build tool (FE) | Vite | 6 | Fast HMR, dev proxy, ESM-native |
| Crypto (browser) | Web Crypto API | Built-in | W3C standard, hardware-backed, non-extractable keys |
| Camera | react-webcam | 7.2 | Simple webcam integration with screenshot capability |

**Zero external crypto libraries.** Both Java and the browser provide everything we need natively.

**Next:** [03 — Protocol Specification](./03-protocol-specification.md) — the exact wire format and API contracts.
