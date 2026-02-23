# 03 — Implementation Detail (Fully Annotated)

> This document provides a line-by-line annotated walkthrough of every source file in the
> Photo Encryption Service, explaining every design decision, every constant, and every
> edge case.

---

## Table of Contents

1. [Project Structure](#1-project-structure)
2. [CryptoApplication.java — Entry Point](#2-cryptoapplicationjava--entry-point)
3. [CryptoProperties.java — Configuration](#3-cryptopropertiesjava--configuration)
4. [CryptoException.java — Error Handling](#4-cryptoexceptionjava--error-handling)
5. [PhotoEncryptionService.java — Core Logic](#5-photoencryptionservicejava--core-logic)
6. [application.yml — Runtime Configuration](#6-applicationyml--runtime-configuration)
7. [PhotoEncryptionServiceTest.java — Test Suite](#7-photoencryptionservicetestjava--test-suite)
8. [build.gradle — Build Configuration](#8-buildgradle--build-configuration)

---

## 1. Project Structure

```
photo-encryption-service/
│
├── build.gradle                          # Gradle build: Spring Boot 3.4.3, Java 17
├── settings.gradle                       # Project name declaration
├── gradlew / gradlew.bat                 # Gradle wrapper (reproducible builds)
│
├── src/
│   ├── main/
│   │   ├── java/com/example/crypto/
│   │   │   ├── CryptoApplication.java    # Spring Boot entry point
│   │   │   ├── config/
│   │   │   │   └── CryptoProperties.java # Master key configuration binding
│   │   │   ├── exception/
│   │   │   │   └── CryptoException.java  # Custom runtime exception
│   │   │   └── service/
│   │   │       └── PhotoEncryptionService.java  # THE core encryption service
│   │   └── resources/
│   │       └── application.yml           # Master key (dev) + config
│   │
│   └── test/
│       └── java/com/example/crypto/
│           └── service/
│               └── PhotoEncryptionServiceTest.java  # 9 unit tests
│
└── doc/                                  # This documentation
```

### Why This Package Layout?

| Package                          | Responsibility |
|----------------------------------|----------------|
| `com.example.crypto`             | Root — contains only the Boot entry point |
| `com.example.crypto.config`      | Spring configuration / properties binding |
| `com.example.crypto.exception`   | Custom exceptions (single layer, no hierarchy) |
| `com.example.crypto.service`     | Business logic (encryption/decryption) |

This follows the standard Spring Boot "package by layer" convention. For a single-service
module, this is simpler than "package by feature" and keeps the codebase navigable.

---

## 2. CryptoApplication.java — Entry Point

```java
package com.example.crypto;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// @SpringBootApplication is a convenience annotation combining:
//   @Configuration       — this class is a Spring configuration source
//   @EnableAutoConfiguration — enable Spring Boot auto-configuration
//   @ComponentScan       — scan this package and sub-packages for @Component, @Service, etc.
@SpringBootApplication

// @ConfigurationPropertiesScan scans for @ConfigurationProperties classes in this package
// and its sub-packages, registering them as beans. Without this, CryptoProperties would
// need either:
//   a) @Component annotation (mixing config concern with component lifecycle), or
//   b) @EnableConfigurationProperties(CryptoProperties.class) here (explicit but verbose)
//
// ConfigurationPropertiesScan is the modern (Spring Boot 2.2+) recommended approach.
@ConfigurationPropertiesScan
public class CryptoApplication {

    public static void main(String[] args) {
        // SpringApplication.run() does the following:
        //   1. Creates the ApplicationContext (bean container)
        //   2. Scans for components (@Service, @ConfigurationProperties, etc.)
        //   3. Binds application.yml values to CryptoProperties
        //   4. Calls @PostConstruct validators (key validation happens HERE)
        //   5. Instantiates PhotoEncryptionService with the validated CryptoProperties
        //   6. The application is ready
        //
        // Since we have no web starter, the app context stays alive only if there are
        // CommandLineRunners, scheduled tasks, or other keep-alive mechanisms. As a pure
        // service library, it would typically be embedded in a larger application.
        SpringApplication.run(CryptoApplication.class, args);
    }
}
```

---

## 3. CryptoProperties.java — Configuration

```java
package com.example.crypto.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Base64;

// @ConfigurationProperties binds properties with the "crypto" prefix from any
// PropertySource (application.yml, environment variables, command-line args, etc.)
// to this POJO's fields via setter methods.
//
// Property binding examples:
//   application.yml:     crypto.master-key: <base64>
//   Environment var:     CRYPTO_MASTER_KEY=<base64>    (Spring relaxed binding)
//   CLI arg:             --crypto.master-key=<base64>
//   System property:     -Dcrypto.masterKey=<base64>
//
// Spring's relaxed binding automatically maps kebab-case (master-key),
// camelCase (masterKey), SCREAMING_SNAKE (MASTER_KEY), etc. to the Java field.
@ConfigurationProperties(prefix = "crypto")
public class CryptoProperties {

    // The master encryption key, stored as a Base64-encoded string.
    //
    // Why Base64?
    //   - A 256-bit key is 32 bytes of arbitrary binary data.
    //   - YAML, environment variables, and command-line args are text-based.
    //   - Base64 encodes arbitrary bytes as safe ASCII characters.
    //   - 32 bytes → 44 Base64 characters (with padding) or 43 (without).
    //
    // Example: a 32-byte key [0x00..0x1F] encodes to:
    //   "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
    private String masterKey;

    // Standard JavaBean getter — Spring calls this during property binding.
    public String getMasterKey() {
        return masterKey;
    }

    // Standard JavaBean setter — Spring calls this to inject the property value.
    // Spring Boot's ConfigurationProperties binding requires a setter (or constructor
    // binding with @ConstructorBinding, but setter binding is the default).
    public void setMasterKey(String masterKey) {
        this.masterKey = masterKey;
    }

    // Convenience method: decodes the Base64 string to raw bytes for use by the
    // encryption service. Returns a fresh byte[] each call (defensive copy is implicit
    // since Base64.decode always allocates a new array).
    public byte[] getDecodedMasterKey() {
        return Base64.getDecoder().decode(masterKey);
    }

    // @PostConstruct runs AFTER Spring has injected all property values but BEFORE
    // the bean is made available to other beans. This gives us fail-fast validation:
    //
    // Timeline:
    //   1. Spring creates CryptoProperties instance
    //   2. Spring calls setMasterKey("dGhpcyBp...") with the value from YAML
    //   3. Spring calls validate() (@PostConstruct)
    //      → If key is missing or wrong size, IllegalStateException is thrown
    //      → Spring aborts application startup with a clear error message
    //   4. Only if validation passes: bean is registered in the ApplicationContext
    //   5. PhotoEncryptionService can now be constructed with this valid bean
    //
    // This is MUCH better than validating at first encrypt() call because:
    //   a) Fail-fast: misconfiguration is caught at deploy time, not at 3 AM when
    //      the first user uploads a photo.
    //   b) Single point of validation: the service layer doesn't need to re-validate.
    //   c) Clear error: "crypto.master-key must be exactly 32 bytes" is more helpful
    //      than a cryptic InvalidKeyException deep in the crypto stack.
    @PostConstruct
    void validate() {
        // Check 1: Key must be present.
        // This catches both missing YAML property and empty string.
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalStateException("crypto.master-key must be configured");
        }

        // Check 2: Key must decode to exactly 32 bytes (256 bits).
        // AES-256 requires a 256-bit key. AES-128 uses 16 bytes, AES-192 uses 24 bytes.
        // If someone provides a 16-byte key, it would silently use AES-128, which is
        // still secure but not what we advertise. Better to enforce the contract.
        byte[] decoded = Base64.getDecoder().decode(masterKey);
        if (decoded.length != 32) {
            throw new IllegalStateException(
                    "crypto.master-key must be exactly 32 bytes (256-bit) after base64 decode, got " + decoded.length);
            // Note: the error message includes the actual byte count to help debugging.
            // This is safe to log because the byte count doesn't leak any key material.
        }
    }
}
```

### Security Considerations for Key Storage

```
┌─────────────────────────────────────────────────────────────────────┐
│                    Key Storage Hierarchy                            │
│                    (most secure → least secure)                     │
│                                                                    │
│  1. Hardware Security Module (HSM)                                 │
│     └─ Key never leaves tamper-resistant hardware                  │
│     └─ AWS CloudHSM, Azure Dedicated HSM, Thales Luna             │
│                                                                    │
│  2. Secrets Manager / Vault                                        │
│     └─ HashiCorp Vault, AWS Secrets Manager, Azure Key Vault       │
│     └─ Key stored encrypted, retrieved at runtime                  │
│     └─ Audit logging, automatic rotation, access control           │
│                                                                    │
│  3. Environment Variable                                           │
│     └─ CRYPTO_MASTER_KEY=<base64>                                  │
│     └─ Not persisted to disk (if set in orchestrator)              │
│     └─ May appear in process listings, docker inspect, crash dumps │
│                                                                    │
│  4. Configuration File (application.yml) ← WE ARE HERE (dev only) │
│     └─ Convenient for development                                  │
│     └─ NEVER commit production keys to version control             │
│     └─ Git history is forever                                      │
└─────────────────────────────────────────────────────────────────────┘
```

---

## 4. CryptoException.java — Error Handling

```java
package com.example.crypto.exception;

// CryptoException extends RuntimeException (unchecked) rather than Exception (checked).
//
// Why unchecked?
//   1. Crypto failures are unrecoverable — there's no reasonable way for the caller
//      to "fix" a decryption failure or a missing algorithm. The data is either valid
//      or it isn't.
//   2. Checked exceptions force every caller to add try/catch or throws declarations,
//      adding boilerplate without adding value.
//   3. Spring's own exceptions (DataAccessException, etc.) follow the same pattern.
//   4. The caller can still catch CryptoException explicitly if they want to handle
//      crypto failures differently (e.g., return HTTP 400 for tampered uploads).
public class CryptoException extends RuntimeException {

    // Constructor 1: Message only.
    // Used for validation failures where there's no underlying cause:
    //   - "Encrypted data too short to contain header"
    //   - "Unsupported format version: 99"
    public CryptoException(String message) {
        super(message);
    }

    // Constructor 2: Message + cause.
    // Used to wrap JCA exceptions while preserving the original stack trace:
    //   - "Encryption failed" + NoSuchAlgorithmException
    //   - "Decryption failed — data may be tampered or key mismatch" + AEADBadTagException
    //
    // The cause is preserved so that:
    //   a) Logging frameworks can print the full exception chain.
    //   b) Debugging can trace back to the exact JCA failure.
    //   c) Tests can assert on the exception type without losing context.
    public CryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

### Exception Flow Diagram

```
┌──────────────────────────────────────────────────────────────────────┐
│                       Exception Handling Flow                        │
│                                                                      │
│  JCA Layer                    Service Layer               Caller     │
│  ─────────                    ─────────────               ──────     │
│                                                                      │
│  NoSuchAlgorithmException ──► CryptoException ──────────► catch or   │
│  InvalidKeyException      ──► ("Encryption failed",       propagate  │
│  IllegalBlockSizeException     cause)                                │
│                                                                      │
│  AEADBadTagException ────────► CryptoException ──────────► catch or  │
│  (tamper, wrong key,           ("Decryption failed —       propagate │
│   corrupted data)               data may be tampered                 │
│                                 or key mismatch",                    │
│                                 cause)                               │
│                                                                      │
│  (no JCA exception) ──────────► CryptoException ──────────► catch or │
│  (validation failure)           ("too short" /              propagate │
│                                  "Unsupported version")              │
│                                                                      │
│  IOException ────────────────► CryptoException ──────────► catch or  │
│  (file I/O)                    ("Failed to encrypt/         propagate│
│                                  decrypt file: <path>",             │
│                                  cause)                              │
└──────────────────────────────────────────────────────────────────────┘
```

---

## 5. PhotoEncryptionService.java — Core Logic

This is the heart of the service. Every line is annotated below.

```java
package com.example.crypto.service;

import com.example.crypto.config.CryptoProperties;
import com.example.crypto.exception.CryptoException;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

// @Service marks this as a Spring-managed singleton bean.
// Spring creates exactly ONE instance at startup and injects it wherever needed.
// Singleton scope is safe here because:
//   - SecretKeySpec is immutable and thread-safe.
//   - SecureRandom is thread-safe (synchronized internally).
//   - Cipher is created per-call (NOT reused — see encrypt()/decrypt()).
@Service
public class PhotoEncryptionService {

    // ──────────────────────────────────────────────────────────────────
    //  CONSTANTS
    // ──────────────────────────────────────────────────────────────────

    // FORMAT_VERSION = 1
    // The first byte of every encrypted output. Serves as a format identifier.
    // If we ever change the encryption scheme (e.g., switch to XChaCha20-Poly1305,
    // use a different IV length, or add AAD), we increment this to 2.
    // The decryptor checks this byte and can route to version-specific logic.
    //
    // Currently, only version 1 is supported. Any other value is rejected.
    private static final byte FORMAT_VERSION = 1;

    // IV_LENGTH = 12 bytes (96 bits)
    // NIST SP 800-38D Section 8.2 specifies that 96-bit IVs are the RECOMMENDED
    // length for GCM. This is the "fast path" — other lengths trigger an additional
    // GHASH step to derive a 96-bit IV internally, which:
    //   a) Adds latency.
    //   b) Reduces the maximum number of safe encryptions per key.
    //   c) Has a slightly different (weaker) security bound.
    //
    // With 12-byte random IVs and a single key, the birthday bound for collision
    // is approximately 2^48 encryptions. After this many encryptions, the key
    // MUST be rotated.
    //
    // For context: if you encrypt 1 million photos per second, it would take
    // ~8.9 years to reach 2^48. This is a very comfortable margin.
    private static final int IV_LENGTH = 12;

    // GCM_TAG_BITS = 128 (16 bytes)
    // The authentication tag length. NIST SP 800-38D allows:
    //   128, 120, 112, 104, 96 bits
    //
    // 128 bits is the maximum and most secure choice:
    //   - Probability of a forged message being accepted: 2^-128
    //   - Shorter tags are only useful when bandwidth is extremely constrained
    //     (e.g., constrained IoT devices). For server-side photo encryption,
    //     the extra 0-4 bytes of tag are negligible.
    //
    // IMPORTANT: If you reduce this to < 128, you MUST also reduce the trust
    // placed in the integrity check. A 96-bit tag has a 2^-96 forgery probability,
    // which is still astronomically small, but 128-bit is standard.
    private static final int GCM_TAG_BITS = 128;

    // ALGORITHM = "AES/GCM/NoPadding"
    // This is the JCA transformation string, formatted as:
    //   "Algorithm/Mode/Padding"
    //
    // - "AES"       → use the AES block cipher
    // - "GCM"       → use Galois/Counter Mode
    // - "NoPadding" → GCM is a stream cipher mode; no padding is needed or allowed.
    //                  Using "PKCS5Padding" here would throw an exception.
    //
    // On OpenJDK 11+, this is provided by the SunJCE provider and uses hardware
    // AES-NI instructions when available (virtually all x86_64 CPUs since 2010,
    // ARM AES extensions since ARMv8).
    private static final String ALGORITHM = "AES/GCM/NoPadding";

    // HEADER_SIZE = 1 + 12 = 13 bytes
    // The fixed-size header prepended to every encrypted output.
    // Used for minimum-length validation in decrypt().
    private static final int HEADER_SIZE = 1 + IV_LENGTH;

    // ──────────────────────────────────────────────────────────────────
    //  INSTANCE FIELDS
    // ──────────────────────────────────────────────────────────────────

    // The AES secret key, wrapped in a SecretKeySpec.
    //
    // SecretKeySpec is:
    //   - Immutable (the internal byte array is copied in the constructor).
    //   - Thread-safe (no mutable state).
    //   - Lightweight (just wraps the key bytes + algorithm name).
    //
    // The key is stored in the JVM heap. For higher security, consider:
    //   - Using a KeyStore-backed key that never exposes raw bytes.
    //   - Using JEP 386 (Foreign Memory) to store the key in off-heap memory
    //     that can be zeroed explicitly.
    //   - Using an HSM where the key never leaves hardware.
    //
    // For this service, heap storage is acceptable. The JVM GC may copy the key
    // bytes around in memory, but this is a standard trade-off for Java applications.
    private final SecretKeySpec secretKey;

    // Cryptographically strong random number generator.
    //
    // SecureRandom is:
    //   - Thread-safe (internally synchronized).
    //   - Backed by OS entropy (/dev/urandom on Linux/macOS, CryptGenRandom on Windows).
    //   - NOT subject to the "seed exhaustion" problem of older /dev/random.
    //   - Automatically reseeded by the OS.
    //
    // We create ONE instance and reuse it across all encrypt() calls. This is both
    // efficient (no per-call initialization) and safe (thread-safe, constantly reseeded).
    //
    // Why not new SecureRandom() per call?
    //   - Unnecessary overhead: SecureRandom initialization may involve a system call.
    //   - No security benefit: reusing SecureRandom doesn't reduce entropy.
    //   - SecureRandom is NOT like java.util.Random — it doesn't have a predictable
    //     internal state that could be reverse-engineered from output.
    private final SecureRandom secureRandom;

    // ──────────────────────────────────────────────────────────────────
    //  CONSTRUCTOR
    // ──────────────────────────────────────────────────────────────────

    // Spring injects CryptoProperties automatically (constructor injection).
    // By the time this constructor runs, CryptoProperties.validate() has already
    // passed, so we know the key is non-null and exactly 32 bytes.
    //
    // Constructor injection (vs. @Autowired field injection) is preferred because:
    //   a) Fields can be final → immutable → thread-safe.
    //   b) Dependencies are explicit in the constructor signature.
    //   c) The object is fully initialized after construction (no partially-constructed state).
    //   d) Easy to construct in tests without Spring (just pass a CryptoProperties instance).
    public PhotoEncryptionService(CryptoProperties properties) {
        // SecretKeySpec(byte[] key, String algorithm)
        // - Copies the key bytes internally (safe if the source array is later modified).
        // - "AES" tells the JCA that this key is for the AES algorithm.
        // - The key length (32 bytes = 256 bits) implicitly selects AES-256 (14 rounds).
        //   If you passed 16 bytes, it would select AES-128 (10 rounds).
        this.secretKey = new SecretKeySpec(properties.getDecodedMasterKey(), "AES");

        // Default SecureRandom uses the platform's best CSPRNG:
        //   - Linux/macOS: NativePRNGNonBlocking (reads /dev/urandom)
        //   - Windows: Windows-PRNG (CryptGenRandom)
        //   - Can be overridden via -Djava.security.egd=file:/dev/./urandom
        this.secureRandom = new SecureRandom();
    }

    // ──────────────────────────────────────────────────────────────────
    //  ENCRYPT
    // ──────────────────────────────────────────────────────────────────

    // encrypt(byte[] plainPhoto) → byte[]
    //
    // Encrypts arbitrary bytes using AES-256-GCM.
    // Despite the name "plainPhoto", this works for ANY byte array.
    // The name reflects the primary use case.
    //
    // Input:  raw photo bytes (any length, including 0)
    // Output: [VERSION(1)][IV(12)][CIPHERTEXT(N)][GCM_TAG(16)]
    //         where N = plainPhoto.length
    //
    // Thread safety: SAFE. Cipher is created per-call, SecureRandom is thread-safe.
    //
    // Performance note: Cipher.getInstance() does a provider lookup each time.
    // This is a known JCA overhead (~microseconds). For extreme throughput, you could
    // use a ThreadLocal<Cipher>, but for photo-sized payloads (millisecond-range
    // encrypt times), the lookup is negligible.
    public byte[] encrypt(byte[] plainPhoto) {
        try {
            // Step 1: Generate a fresh 12-byte random IV.
            //
            // CRITICAL: A new random IV MUST be generated for EVERY encryption.
            // Reusing an IV with the same key in GCM is CATASTROPHIC:
            //   - The authentication key (GHASH subkey) is leaked.
            //   - XOR of the two plaintexts is revealed.
            //   - Full plaintext recovery may be possible.
            //
            // This is NOT theoretical — practical attacks exist (e.g., "Nonce-Disrespecting
            // Adversaries" paper by Böck, Zauner, Devlin, Somorovsky, Jovanovic, 2016).
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);

            // Step 2: Initialize the AES-GCM cipher for encryption.
            //
            // Cipher.getInstance() creates a NEW Cipher instance (not shared between threads).
            // This is important: Cipher is NOT thread-safe and MUST NOT be reused
            // across concurrent encrypt()/decrypt() calls.
            Cipher cipher = Cipher.getInstance(ALGORITHM);

            // GCMParameterSpec(int tLen, byte[] src):
            //   tLen = tag length in BITS (128 = 16 bytes)
            //   src  = the IV bytes
            //
            // cipher.init(ENCRYPT_MODE, key, spec) sets up:
            //   - AES key schedule (expand 256-bit key to 15 round keys)
            //   - Initial counter block: J0 = IV || 0x00000001
            //   - GHASH hash subkey: H = AES(K, 0^128)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));

            // Step 3: Encrypt the plaintext.
            //
            // doFinal() performs:
            //   a) CTR-mode encryption: XOR plaintext with AES-generated keystream.
            //   b) GHASH computation over the ciphertext.
            //   c) Tag generation: XOR GHASH result with AES(K, J0).
            //   d) Appends the 16-byte tag to the ciphertext.
            //
            // Returns: byte[plainPhoto.length + 16]
            //          (ciphertext bytes || 16-byte authentication tag)
            //
            // Memory: allocates a new byte array. The plaintext is not modified.
            byte[] ciphertext = cipher.doFinal(plainPhoto);

            // Step 4: Assemble the wire format.
            //
            // ByteBuffer is used for efficient, readable binary packing.
            // Total size: 1 (version) + 12 (IV) + plainPhoto.length + 16 (tag)
            //           = HEADER_SIZE + ciphertext.length
            ByteBuffer buffer = ByteBuffer.allocate(HEADER_SIZE + ciphertext.length);
            buffer.put(FORMAT_VERSION);   // Byte 0:     version identifier
            buffer.put(iv);               // Bytes 1-12: the random IV (needed for decryption)
            buffer.put(ciphertext);       // Bytes 13+:  ciphertext + GCM tag
            return buffer.array();

        } catch (Exception e) {
            // Catch-all for JCA exceptions:
            //   - NoSuchAlgorithmException (AES/GCM not available — shouldn't happen)
            //   - NoSuchPaddingException (NoPadding not recognized — shouldn't happen)
            //   - InvalidKeyException (key is wrong size — prevented by CryptoProperties)
            //   - InvalidAlgorithmParameterException (bad IV — prevented by our code)
            //   - IllegalBlockSizeException (shouldn't happen with GCM)
            //   - BadPaddingException (shouldn't happen during encryption)
            //
            // In practice, if this catch block is reached, something is fundamentally
            // wrong with the JVM's crypto provider. Wrapping in CryptoException provides
            // a clean API to callers.
            throw new CryptoException("Encryption failed", e);
        }
    }

    // ──────────────────────────────────────────────────────────────────
    //  DECRYPT
    // ──────────────────────────────────────────────────────────────────

    // decrypt(byte[] encryptedData) → byte[]
    //
    // Decrypts data produced by encrypt(). Verifies integrity via GCM auth tag.
    //
    // Input:  [VERSION(1)][IV(12)][CIPHERTEXT(N)][GCM_TAG(16)]
    // Output: original plaintext bytes
    // Throws: CryptoException if data is tampered, truncated, wrong key, or wrong version.
    //
    // SECURITY: If the authentication tag doesn't match, NO plaintext is returned.
    // GCM decryption is "all-or-nothing" — this prevents partial-decryption oracle attacks.
    public byte[] decrypt(byte[] encryptedData) {
        // Validation 1: Minimum length check.
        // The smallest valid encrypted output is:
        //   1 (version) + 12 (IV) + 0 (empty plaintext) + 16 (tag) = 29 bytes
        //
        // However, we check for HEADER_SIZE (13) as a first pass. Even if the data
        // is 13-28 bytes, the Cipher.doFinal() will fail because there aren't enough
        // bytes for the 16-byte tag, and AEADBadTagException will be thrown.
        //
        // This check catches obviously malformed input before we attempt any parsing.
        if (encryptedData.length < HEADER_SIZE) {
            throw new CryptoException("Encrypted data too short to contain header");
        }

        // Use ByteBuffer for structured parsing of the binary format.
        // ByteBuffer.wrap() does NOT copy the array — it creates a view.
        ByteBuffer buffer = ByteBuffer.wrap(encryptedData);

        // Validation 2: Version check.
        // Read the first byte and verify it's a supported version.
        // If we add version 2 in the future, this would become a switch/if-else
        // that routes to version-specific decryption logic.
        byte version = buffer.get();
        if (version != FORMAT_VERSION) {
            throw new CryptoException("Unsupported format version: " + version);
        }

        // Extract the 12-byte IV from positions 1-12.
        // This is the same random IV that was generated during encryption.
        // It MUST match exactly for the CTR counter sequence to be identical,
        // which is required for correct decryption.
        byte[] iv = new byte[IV_LENGTH];
        buffer.get(iv);

        // Extract the remaining bytes: ciphertext + 16-byte GCM tag.
        // buffer.remaining() = encryptedData.length - 13 (header already consumed).
        // The last 16 bytes of this array are the authentication tag.
        // Java's GCM Cipher.doFinal() expects them appended to the ciphertext.
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);

        try {
            // Initialize cipher for decryption with the SAME key and IV used during encryption.
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));

            // doFinal() performs:
            //   a) Separate ciphertext body from the last 16 bytes (tag).
            //   b) CTR-mode decryption: XOR ciphertext with AES-generated keystream.
            //   c) Recompute GHASH over the ciphertext → compute expected tag.
            //   d) Constant-time comparison of computed tag vs received tag.
            //   e) If tags MATCH: return plaintext.
            //   f) If tags DON'T MATCH: throw AEADBadTagException (subclass of BadPaddingException).
            //
            // CRITICAL: If doFinal() throws, the plaintext is NOT returned.
            // Even though Java internally decrypts the data to compute the tag,
            // it does NOT expose the plaintext when verification fails.
            // This prevents chosen-ciphertext attacks.
            return cipher.doFinal(ciphertext);

        } catch (Exception e) {
            // This catch handles:
            //   - AEADBadTagException: tag mismatch (tampered data, wrong key, corrupted IV)
            //   - Other JCA exceptions (extremely rare)
            //
            // SECURITY: We intentionally use the SAME error message for all failure modes.
            // Distinguishing between "wrong key", "tampered data", and "corrupted tag"
            // would create an oracle that attackers could exploit to narrow down the failure
            // cause and potentially mount adaptive attacks.
            //
            // The original exception is preserved in the cause chain for internal debugging/logging.
            throw new CryptoException("Decryption failed — data may be tampered or key mismatch", e);
        }
    }

    // ──────────────────────────────────────────────────────────────────
    //  FILE-BASED CONVENIENCE METHODS
    // ──────────────────────────────────────────────────────────────────

    // encryptFile(Path input, Path output)
    //
    // Reads an entire file into memory, encrypts it, writes the result.
    //
    // Memory usage: 2x file size (plaintext + encrypted form simultaneously in memory).
    // For a 10 MB photo: ~20 MB heap usage during encryption.
    //
    // Suitable for: typical photos (1-50 MB).
    // NOT suitable for: very large files (>100 MB). For those, use CipherOutputStream
    // with streaming, but that adds significant complexity to handle GCM's tag correctly.
    //
    // The output file is created atomically by Files.write() — if the JVM crashes
    // mid-write, you get either the complete file or no file at all (on most filesystems).
    public void encryptFile(Path input, Path output) {
        try {
            byte[] plainData = Files.readAllBytes(input);
            byte[] encrypted = encrypt(plainData);
            Files.write(output, encrypted);
        } catch (IOException e) {
            // IOException is wrapped separately from CryptoException because:
            //   - encrypt() might throw CryptoException (caught by caller, not here)
            //   - File I/O failures are a different failure mode
            //   - The path is included for debuggability
            throw new CryptoException("Failed to encrypt file: " + input, e);
        }
    }

    // decryptFile(Path input, Path output)
    //
    // Reads an encrypted file, decrypts it, writes the plaintext.
    //
    // Same memory considerations as encryptFile().
    //
    // If decryption fails (tampered file, wrong key), CryptoException is thrown
    // and the output file is NOT created (decrypt() throws before Files.write()
    // is reached).
    public void decryptFile(Path input, Path output) {
        try {
            byte[] encryptedData = Files.readAllBytes(input);
            byte[] decrypted = decrypt(encryptedData);
            Files.write(output, decrypted);
        } catch (IOException e) {
            throw new CryptoException("Failed to decrypt file: " + input, e);
        }
    }
}
```

### Thread Safety Summary

```
┌────────────────────────────┬──────────────────────────────────────────────┐
│ Component                  │ Thread Safety                                │
├────────────────────────────┼──────────────────────────────────────────────┤
│ PhotoEncryptionService     │ ✅ SAFE — singleton with no mutable state    │
│ SecretKeySpec (secretKey)  │ ✅ SAFE — immutable after construction       │
│ SecureRandom               │ ✅ SAFE — internally synchronized            │
│ Cipher                     │ ✅ SAFE — created per method call (local)    │
│ ByteBuffer                 │ ✅ SAFE — created per method call (local)    │
│ Constants (static final)   │ ✅ SAFE — immutable                          │
└────────────────────────────┴──────────────────────────────────────────────┘
```

---

## 6. application.yml — Runtime Configuration

```yaml
crypto:
  # 256-bit (32-byte) master key, base64-encoded
  # In production, override via environment variable: CRYPTO_MASTER_KEY
  # or use a secrets manager (e.g., HashiCorp Vault, AWS Secrets Manager)
  master-key: dGhpcyBpcyBhIDMyLWJ5dGUga2V5ISEhMTIzNDU2Nzg=
```

### Property Binding Deep Dive

```
application.yml                     CryptoProperties
─────────────                       ────────────────
crypto:
  master-key: dGhpc...    ──────►   setMasterKey("dGhpc...")
                                         │
                                         ▼
                                    @PostConstruct validate()
                                         │
                                    Base64.decode("dGhpc...")
                                         │
                                         ▼
                                    "this is a 32-byte key!!!12345678"
                                    (32 bytes ✓)
```

### Spring Relaxed Binding

All of these resolve to the same Java field `masterKey`:

| Source            | Property Name           | Example |
|-------------------|-------------------------|---------|
| YAML              | `master-key`            | `crypto.master-key: <value>` |
| Environment Var   | `CRYPTO_MASTER_KEY`     | `export CRYPTO_MASTER_KEY=<value>` |
| System Property   | `crypto.masterKey`      | `-Dcrypto.masterKey=<value>` |
| CLI Argument      | `--crypto.master-key`   | `java -jar app.jar --crypto.master-key=<value>` |

### Production Override Example

```bash
# Docker
docker run -e CRYPTO_MASTER_KEY="$(openssl rand -base64 32)" myapp

# Kubernetes Secret
apiVersion: v1
kind: Secret
metadata:
  name: crypto-secrets
data:
  CRYPTO_MASTER_KEY: <base64-of-base64-key>  # double-encoded: K8s base64 wrapping the key's base64

# Vault Agent Injector (HashiCorp)
vault kv put secret/myapp crypto.master-key="$(openssl rand -base64 32)"
```

### Generating a Secure Key

```bash
# Generate a cryptographically random 256-bit key (base64-encoded)
openssl rand -base64 32

# Example output: "K7gNU3sdo+OL0wNhqoVWhr3g6s1xYv72ol/pe/Unols="
# This is 32 random bytes encoded as 44 base64 characters.
```

---

## 7. PhotoEncryptionServiceTest.java — Test Suite

```java
// Test class is package-private (no 'public' modifier).
// JUnit 5 allows package-private test classes and methods, reducing boilerplate.
// The test class is NOT a Spring test — it uses plain JUnit 5 with no Spring context.
// This makes tests fast (no Spring startup) and focused (testing crypto logic, not wiring).
class PhotoEncryptionServiceTest {

    private PhotoEncryptionService service;

    // @BeforeEach runs before EVERY test method.
    // Each test gets a service with a FRESH random key.
    // This ensures tests are isolated and don't depend on a specific key value.
    @BeforeEach
    void setUp() {
        service = createServiceWithKey(generateRandomKey());
    }
```

### Test 1: Roundtrip — encrypt then decrypt recovers original data

```java
    @Test
    void encryptAndDecrypt_roundtrip_returnsOriginalData() {
        // Simulate photo data. In reality, this would be JPEG/PNG bytes.
        // The algorithm is format-agnostic — it encrypts raw bytes.
        byte[] original = "fake-photo-data-jpeg-header-bytes".getBytes();

        byte[] encrypted = service.encrypt(original);
        byte[] decrypted = service.decrypt(encrypted);

        // The fundamental contract: decrypt(encrypt(x)) == x
        assertThat(decrypted).isEqualTo(original);
    }
```

**What this tests**: The most basic property — data survives a round trip through
encryption and decryption. If this fails, the service is fundamentally broken.

### Test 2: Wire format correctness

```java
    @Test
    void encrypt_producesCorrectFormat() {
        byte[] original = "test".getBytes();  // 4 bytes

        byte[] encrypted = service.encrypt(original);

        // Expected size: 1 (version) + 12 (IV) + 4 (ciphertext) + 16 (tag) = 33
        assertThat(encrypted.length).isEqualTo(1 + 12 + original.length + 16);

        // First byte must be version 1
        assertThat(encrypted[0]).isEqualTo((byte) 1);
    }
```

**What this tests**: The output format matches the specification. The size formula is
deterministic, and the version byte is correct.

### Test 3: Random IV produces different ciphertext

```java
    @Test
    void encrypt_producesDifferentCiphertextEachTime() {
        byte[] original = "same-input".getBytes();

        byte[] encrypted1 = service.encrypt(original);
        byte[] encrypted2 = service.encrypt(original);

        // Different IVs → different ciphertext (even with same key and plaintext)
        assertThat(encrypted1).isNotEqualTo(encrypted2);

        // But both decrypt to the same plaintext
        assertThat(service.decrypt(encrypted1)).isEqualTo(original);
        assertThat(service.decrypt(encrypted2)).isEqualTo(original);
    }
```

**What this tests**: This is a **critical security property**. If the same plaintext
encrypted twice produces the same ciphertext, it means either:
- The IV is constant (catastrophic for GCM).
- The SecureRandom is broken.
- There is a coding error that reuses the IV.

This test would catch all of these bugs.

### Test 4: Tamper detection

```java
    @Test
    void decrypt_detectsTamperedCiphertext() {
        byte[] original = "sensitive-photo".getBytes();
        byte[] encrypted = service.encrypt(original);

        // Flip one bit in the ciphertext area (byte 15 is after the 13-byte header).
        // This simulates an attacker modifying the encrypted data in transit or storage.
        encrypted[15] ^= 0x01;  // XOR with 1 flips the least significant bit

        // GCM's authentication tag must detect this modification.
        assertThatThrownBy(() -> service.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Decryption failed");
    }
```

**What this tests**: GCM's integrity guarantee. Even a single bit flip in the
ciphertext, IV, or tag causes the authentication check to fail.

### Test 5: Wrong key rejection

```java
    @Test
    void decrypt_failsWithWrongKey() {
        byte[] original = "secret-photo".getBytes();
        byte[] encrypted = service.encrypt(original);

        // Create a second service with a DIFFERENT random key.
        PhotoEncryptionService otherService = createServiceWithKey(generateRandomKey());

        // Decrypting with the wrong key produces wrong keystream → wrong GHASH → tag mismatch.
        assertThatThrownBy(() -> otherService.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Decryption failed");
    }
```

**What this tests**: Data encrypted with key A cannot be decrypted with key B.
The failure mode is the same as tamper detection (AEADBadTagException), which is
intentional — we don't want to leak whether the failure was due to a wrong key
vs. corrupted data.

### Test 6: Empty input

```java
    @Test
    void encryptAndDecrypt_emptyInput() {
        byte[] original = new byte[0];

        byte[] encrypted = service.encrypt(original);
        byte[] decrypted = service.decrypt(encrypted);

        assertThat(decrypted).isEqualTo(original);
    }
```

**What this tests**: Edge case — zero-length plaintext. The output should be exactly
29 bytes: 1 (version) + 12 (IV) + 0 (ciphertext) + 16 (tag). The GCM tag is still
computed even with no ciphertext (it authenticates the "empty message").

### Test 7: Too-short input rejection

```java
    @Test
    void decrypt_rejectsTooShortData() {
        byte[] tooShort = new byte[5];  // Less than 13-byte header

        assertThatThrownBy(() -> service.decrypt(tooShort))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("too short");
    }
```

**What this tests**: The pre-crypto validation check. Garbage input that's too short
to even contain a header is rejected before any crypto operations.

### Test 8: Wrong version rejection

```java
    @Test
    void decrypt_rejectsWrongVersion() {
        byte[] encrypted = service.encrypt("test".getBytes());
        encrypted[0] = 99;  // Set version to unsupported value

        assertThatThrownBy(() -> service.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Unsupported format version");
    }
```

**What this tests**: The version byte check. This ensures that if we ever release
version 2 of the format, old version-1 code rejects version-2 data cleanly instead
of silently producing garbage.

### Test 9: File-based roundtrip

```java
    @Test
    void encryptFileAndDecryptFile_roundtrip(@TempDir Path tempDir) throws Exception {
        byte[] original = "photo-file-contents-with-binary-data".getBytes();
        Path inputFile = tempDir.resolve("photo.jpg");
        Path encryptedFile = tempDir.resolve("photo.enc");
        Path decryptedFile = tempDir.resolve("photo-decrypted.jpg");

        Files.write(inputFile, original);

        service.encryptFile(inputFile, encryptedFile);
        service.decryptFile(encryptedFile, decryptedFile);

        assertThat(Files.readAllBytes(decryptedFile)).isEqualTo(original);
    }
```

**What this tests**: The file-based convenience methods work correctly end-to-end.
`@TempDir` provides a temporary directory that JUnit 5 creates before the test and
deletes after the test, ensuring no test artifacts are left on disk.

### Test Utility Methods

```java
    // Creates a PhotoEncryptionService with a specific key, bypassing Spring.
    // This is possible because we use constructor injection — no Spring context needed.
    private static PhotoEncryptionService createServiceWithKey(byte[] key) {
        CryptoProperties properties = new CryptoProperties();
        properties.setMasterKey(Base64.getEncoder().encodeToString(key));
        return new PhotoEncryptionService(properties);
    }

    // Generates a random 256-bit key for test isolation.
    // Each test gets its own key, preventing cross-test dependencies.
    private static byte[] generateRandomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }
```

---

## 8. build.gradle — Build Configuration

```groovy
plugins {
    id 'java'                                        // Java compilation + test support
    id 'org.springframework.boot' version '3.4.3'    // Spring Boot plugin: bootJar, bootRun
    id 'io.spring.dependency-management' version '1.1.7'  // BOM-based dependency management
}

group = 'com.example'
version = '0.0.1-SNAPSHOT'

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)  // Compile with Java 17
        // Java 17 is the current LTS version.
        // Spring Boot 3.x requires Java 17 minimum (uses jakarta.* namespace).
    }
}

repositories {
    mavenCentral()  // Fetch dependencies from Maven Central
}

dependencies {
    // spring-boot-starter: core Spring Boot (auto-config, logging, YAML support)
    // Does NOT include web server — this is a service library, not a REST API.
    // Includes: spring-core, spring-context, spring-boot-autoconfigure, logback, snakeyaml
    implementation 'org.springframework.boot:spring-boot-starter'

    // spring-boot-starter-test: JUnit 5, Mockito, AssertJ, Spring Test
    // 'testImplementation' = only on test classpath, not in production JAR.
    testImplementation 'org.springframework.boot:spring-boot-starter-test'
}

tasks.named('test') {
    useJUnitPlatform()  // Use JUnit 5 (Jupiter) test engine, not JUnit 4
}
```

### Dependency Tree

```
spring-boot-starter
├── spring-boot
│   ├── spring-core
│   └── spring-context
├── spring-boot-autoconfigure
├── logback-classic (logging)
├── snakeyaml (YAML parsing)
└── jakarta.annotation-api (@PostConstruct)

spring-boot-starter-test
├── junit-jupiter (JUnit 5)
├── assertj-core (fluent assertions)
├── mockito-core (mocking)
└── spring-test (Spring testing support)
```

Note: **No external crypto libraries** (Bouncy Castle, etc.) are needed. All cryptographic
operations use the built-in Java Cryptography Architecture (JCA) provided by the JDK's
`SunJCE` provider.
