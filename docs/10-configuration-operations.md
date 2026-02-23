# 10 — Configuration & Operations

How to configure, run, and deploy the system. Production hardening checklist.

---

## 10.1 application.yml Breakdown

```yaml
crypto:
  # ── Master Key (at-rest encryption) ──────────────────────────
  # 256-bit (32-byte) AES key, base64-encoded.
  # The pre-existing PhotoEncryptionService uses this key.
  # NEVER commit a real key to source control.
  master-key: dGhpcyBpcyBhIDMyLWJ5dGUga2V5ISEhMTIzNDU2Nzg=

  # ── ECDH Session Configuration ──────────────────────────────
  session:
    ttl-minutes: 5        # How long a session lives before auto-expiry
    max-active: 1000      # Maximum concurrent sessions in memory

spring:
  servlet:
    multipart:
      max-file-size: 10MB     # Maximum single file size
      max-request-size: 12MB  # Maximum total request size (file + form fields)

cors:
  allowed-origins: http://localhost:5173  # Vite dev server
```

### Configuration Properties Mapping

```
YAML path                    → Java field                           → Default
─────────────────────────────────────────────────────────────────────────────
crypto.master-key            → CryptoProperties.masterKey           → (required)
crypto.session.ttl-minutes   → CryptoProperties.Session.ttlMinutes  → 5
crypto.session.max-active    → CryptoProperties.Session.maxActive   → 1000
cors.allowed-origins         → WebConfig.allowedOrigins              → (required)
```

### Environment Variable Overrides

Spring Boot's relaxed binding lets you override any property via environment variables:

```bash
# Override master key (CRITICAL for production)
export CRYPTO_MASTER_KEY=<base64-encoded-32-byte-key>

# Override session TTL
export CRYPTO_SESSION_TTL_MINUTES=10

# Override session capacity
export CRYPTO_SESSION_MAX_ACTIVE=5000

# Override CORS origins (comma-separated for multiple)
export CORS_ALLOWED_ORIGINS=https://app.example.com,https://staging.example.com

# Override multipart limits
export SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE=20MB
export SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE=25MB
```

---

## 10.2 How to Run (Development)

### Prerequisites

- Java 17+
- Node.js 18+
- Gradle wrapper included (no global Gradle needed)

### Start Backend

```bash
# From project root
./gradlew bootRun

# Server starts on http://localhost:8080
# Endpoints:
#   POST http://localhost:8080/api/crypto/sessions
#   POST http://localhost:8080/api/photos
```

### Start Frontend

```bash
# From project root
cd frontend
npm install    # first time only
npm run dev

# Dev server starts on http://localhost:5173
# API calls to /api/* are proxied to localhost:8080
```

### Run Tests

```bash
# Backend tests (25 tests)
./gradlew test

# Frontend TypeScript check
cd frontend && npx tsc --noEmit
```

---

## 10.3 Vite Dev Proxy

**File:** `frontend/vite.config.ts`

```typescript
server: {
  proxy: {
    '/api': {
      target: 'http://localhost:8080',
      changeOrigin: true,
    },
  },
},
```

**How it works:**
1. Browser makes request to `http://localhost:5173/api/crypto/sessions`
2. Vite intercepts URLs starting with `/api`
3. Vite forwards the request to `http://localhost:8080/api/crypto/sessions`
4. Response flows back through Vite to the browser

**Why proxy?** Without it, the browser would make cross-origin requests (port 5173 → 8080), requiring CORS headers. The proxy makes everything same-origin from the browser's perspective.

**`changeOrigin: true`** — sets the `Host` header to match the target (`localhost:8080`) instead of the source (`localhost:5173`). Some backend frameworks check the Host header.

---

## 10.4 CORS Configuration

**File:** `src/main/java/com/example/crypto/config/WebConfig.java`

```java
registry.addMapping("/api/**")
    .allowedOrigins(allowedOrigins.split(","))
    .allowedMethods("GET", "POST", "OPTIONS")
    .allowedHeaders("*")
    .maxAge(3600);
```

- `"/api/**"` — applies only to API endpoints
- `allowedOrigins` — comma-separated from config. Only these origins can make cross-origin requests.
- `"OPTIONS"` — needed for CORS preflight requests
- `maxAge(3600)` — browser caches CORS preflight responses for 1 hour

**In production:** Change `cors.allowed-origins` to your actual frontend domain(s).

---

## 10.5 Spring Boot @EnableScheduling

**File:** `src/main/java/com/example/crypto/CryptoApplication.java`

```java
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling          // ← Added for SessionKeyStore.purgeExpired()
public class CryptoApplication { ... }
```

This enables Spring's task scheduler, which runs `SessionKeyStore.purgeExpired()` every 60 seconds. Without `@EnableScheduling`, the `@Scheduled` annotation on `purgeExpired()` would be silently ignored and expired sessions would never be cleaned up.

---

## 10.6 Multipart Configuration

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 10MB
      max-request-size: 12MB
```

- `max-file-size` — maximum size of a single uploaded file (the encrypted photo)
- `max-request-size` — maximum size of the entire multipart request (file + form fields)

The 2 MB difference accounts for the form fields (sessionId, clientPublicKey JSON, base64 IV) and multipart boundary overhead.

**If the photo exceeds 10MB:** Spring returns 413 Payload Too Large before our code is even invoked.

---

## 10.7 Production Hardening Checklist

### Critical

| Item | Current State | Production Action |
|------|--------------|-------------------|
| Master key | Hardcoded in application.yml | Use environment variable or secrets manager (Vault, AWS Secrets Manager) |
| HTTPS | Not configured | Enable TLS (required for ECDH security against active MITM) |
| CORS origins | `localhost:5173` | Set to actual frontend domain |
| Rate limiting | None | Add per-IP rate limiting on `/api/crypto/sessions` |
| Photo storage | In-memory (discarded) | Persist `storedEncrypted` to object storage (S3, GCS) |
| Key rotation | No rotation mechanism | Implement master key rotation with key versioning |

### Recommended

| Item | Current State | Production Action |
|------|--------------|-------------------|
| Session store | `ConcurrentHashMap` (single JVM) | For multi-instance: use Redis with TTL |
| Logging | Default Spring logging | Add structured logging, redact sensitive fields |
| Metrics | None | Add Micrometer metrics: session count, upload latency, error rates |
| Health check | Default actuator | Expose `/actuator/health` for load balancer |
| Request validation | Basic (null checks) | Add input size limits, JWK field validation |
| Observability | None | Add request tracing (e.g., Spring Cloud Sleuth) |

### Scaling Considerations

```
SINGLE INSTANCE:
  ConcurrentHashMap is perfect — fast, thread-safe, no external dependencies.

MULTIPLE INSTANCES (behind load balancer):
  Problem: Session created on instance A, upload hits instance B.
  Instance B doesn't have the key pair → 400 error.

  Solutions:
  1. Sticky sessions (route by sessionId) — simplest
  2. Redis session store — SessionKeyStore backed by Redis with TTL
  3. Stateless protocol — encode server's encrypted private key in the session response
     (more complex, requires careful design)

  For most deployments, sticky sessions + health checks is sufficient.
```

---

## 10.8 Generating a Production Master Key

```bash
# Generate a cryptographically random 32-byte key, base64-encoded
openssl rand -base64 32

# Example output: K7gNU3sdo+OL0wNhqoVWhr3g6s1xYv72ol/pe/Unols=

# Set as environment variable
export CRYPTO_MASTER_KEY="K7gNU3sdo+OL0wNhqoVWhr3g6s1xYv72ol/pe/Unols="
```

**NEVER:**
- Commit the production key to git
- Share the key in plaintext via Slack/email
- Use the same key across environments (dev/staging/prod)
- Use a human-memorable string (insufficient entropy)

**DO:**
- Generate with `openssl rand` or equivalent CSPRNG
- Store in a secrets manager (HashiCorp Vault, AWS Secrets Manager, GCP Secret Manager)
- Rotate periodically (requires key versioning in the storage format)
- Restrict access to the key (IAM policies, least privilege)

---

## 10.9 Directory Reference

```
Key files for operations:

  Configuration:
    src/main/resources/application.yml     — all runtime config

  Entry point:
    src/main/java/.../CryptoApplication.java — @SpringBootApplication

  Build:
    build.gradle                           — dependencies, Java version
    frontend/package.json                  — frontend dependencies

  Run:
    ./gradlew bootRun                      — start backend (port 8080)
    cd frontend && npm run dev             — start frontend (port 5173)

  Test:
    ./gradlew test                         — run all 25 backend tests
    cd frontend && npx tsc --noEmit        — TypeScript type check

  Build for production:
    ./gradlew build                        — produces build/libs/*.jar
    cd frontend && npm run build           — produces frontend/dist/
```
