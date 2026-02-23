# Hybrid ECDH + AES-256-GCM Photo Encryption — Documentation Index

A complete documentation suite for the end-to-end encrypted photo upload system.
Read in order for a learner's progression from concepts to implementation.

## Document Map

| # | Document | What You'll Learn |
|---|----------|-------------------|
| 01 | [Cryptography Concepts](./01-cryptography-concepts.md) | Symmetric vs asymmetric encryption, why we need both, Diffie-Hellman explained with analogies, elliptic curves, HKDF, AES-GCM — all prerequisites before touching code |
| 02 | [Architecture Overview](./02-architecture-overview.md) | System boundaries, two-layer encryption model (transport vs at-rest), project structure, Spring Boot + React stack, component responsibilities |
| 03 | [Protocol Specification](./03-protocol-specification.md) | The exact wire protocol: session creation, key exchange format (JWK), multipart upload schema, response shapes, error codes, timing constraints |
| 04 | [Frontend-Backend Calling Sequence](./04-calling-sequence.md) | Ultra-detailed sequence diagrams tracing every HTTP call, every crypto operation, every byte transformation from button click to stored ciphertext |
| 05 | [Backend Implementation Details](./05-backend-implementation.md) | Line-by-line walkthrough of every Java class: KeyExchangeService, SessionKeyStore, PhotoUploadService, JwkUtil, controllers, config, exception handling |
| 06 | [Frontend Implementation Details](./06-frontend-implementation.md) | Line-by-line walkthrough of every TypeScript file: cryptoService (Web Crypto API), apiService, useSecurePhotoCapture hook, PhotoCapture component |
| 07 | [HKDF Deep Dive](./07-hkdf-deep-dive.md) | RFC 5869 extract-then-expand, why raw ECDH output isn't safe, parameter matching between Java and Web Crypto, worked numerical example |
| 08 | [Security Analysis](./08-security-analysis.md) | Threat model, what attacks are prevented (replay, eavesdropping, tampering), what isn't covered (active MITM), forward secrecy properties, common pitfalls |
| 09 | [Testing Strategy](./09-testing-strategy.md) | Every test class explained: unit tests, integration test design, how FullFlowIntegrationTest simulates a browser, what each assertion proves |
| 10 | [Configuration & Operations](./10-configuration-operations.md) | application.yml breakdown, environment variables, CORS setup, Vite proxy, how to run, how to deploy, production hardening checklist |

## How to Read

**If you're new to cryptography:** Start at 01 and read sequentially.

**If you understand crypto but want to see the architecture:** Start at 02, then jump to 04.

**If you want to understand the code immediately:** Start at 04 (calling sequence), then read 05 + 06 side by side.

**If you're reviewing for security:** Go straight to 08, then 03 for the wire protocol.

## Project Coordinates

- **Backend:** Spring Boot 3.4.3, Java 17, Gradle
- **Frontend:** React 19, TypeScript, Vite 6
- **Crypto:** ECDH P-256 + HKDF-SHA256 + AES-256-GCM
- **No external crypto libraries** — JCA (Java) and Web Crypto API (browser) only
