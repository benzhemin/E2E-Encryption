# AES-GCM Transmission Format: Detailed Specification

## Overview

This document describes the complete transmission format and process for AES-GCM authenticated encryption, covering the `IV || ciphertext || tag` structure used in network protocols and cryptographic implementations.

## 1. Byte-Level Structure

### NIST SP 800-38D Compliant Format

```
┌─────────────────────────────────────────────────────────────────────┐
│  0-11 bytes   │  12 to (N-17) bytes  │  (N-16) to (N-1) bytes       │
├───────────────┼──────────────────────┼──────────────────────────────┤
│      IV       │     CIPHERTEXT       │           TAG                │
│   (96 bits)   │    (variable)        │         (128 bits)           │
└───────────────┴──────────────────────┴──────────────────────────────┘
       ↑                ↑                        ↑
   Decryptor       Decryptor               Decryptor
   extracts as     decrypts using          verifies
   J0 base         IV-derived              integrity
```

**Total Message Size**: `12 + len(ciphertext) + 16` bytes

### Field Specifications

| Field | Size | Description |
|-------|------|-------------|
| IV (Nonce) | 12 bytes (96 bits) | Unique per message, never repeat with same key |
| Ciphertext | Variable | Encrypted plaintext (same length as plaintext) |
| Tag | 16 bytes (128 bits) | Authentication tag for integrity verification |

## 2. Design Rationale

### Why This Ordering?

#### Option A: IV || ciphertext || tag (RECOMMENDED)
- Single buffer, sequential read
- No parsing overhead
- NIST SP 800-38D Section 5.2.1.1 compliant

#### Option B: Tag || IV || ciphertext
- Requires seeking to end for tag verification before decryption
- Needs full message in memory before processing
- Inefficient for streaming

#### Option C: Interleaved (per-block tags)
- Massive overhead
- 16 bytes tag per 16 bytes data
- Not used in practice

### Efficiency Comparison

```
┌─────────────────────────────────────────────────────────────────┐
│                    TRANSMISSION EFFICIENCY                       │
├─────────────────────────────────────────────────────────────────┤
│                                                                  │
│   Option A: IV || ciphertext || tag                             │
│   └── Single buffer, sequential read, no parsing overhead        │
│                                                                  │
│   Option B: Tag || IV || ciphertext                             │
│   └── Must seek to end for tag verification before decrypt       │
│       (requires full message in memory)                          │
│                                                                  │
│   Option C: Interleaved (e.g., per-block tags)                  │
│   └── Massive overhead, 16 bytes tag per 16 bytes data           │
│                                                                  │
│   NIST RECOMMENDS: Prepended IV (Section 5.2.1.1)               │
│   "The IV may be any length, but 96 bits is recommended"        │
│                                                                  │
└─────────────────────────────────────────────────────────────────┘
```

## 3. Complete Transmission Flow

### Client Side (Encryption)

#### Step 1: Memory Allocation
```c
// Allocate buffer for IV + ciphertext + tag
size_t plaintext_len = strlen(plaintext);
size_t total_len = 12 + plaintext_len + 16;  // IV + ciphertext + tag

uint8_t *buffer = malloc(total_len);
if (!buffer) return ERROR_ALLOCATION;

// Buffer layout:
// [IV:12][PADDING for alignment][plaintext][TAG:16]
```

#### Step 2: IV Generation (Cryptographically Secure)
```c
// Method 1: /dev/urandom (Unix/Linux)
int fd = open("/dev/urandom", O_RDONLY);
read(fd, buffer, 12);
close(fd);

// Method 2: getrandom() syscall (Linux 3.17+)
getrandom(buffer, 12, 0);

// Method 3: RDRAND instruction (Intel hardware)
// (Use via OpenSSL or crypto library)
RAND_bytes(buffer, 12);

// CRITICAL: IV must be unique for each encryption with same key
```

#### Step 3: GCM Encryption (Single-Pass)
```c
// Using OpenSSL EVP API
EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
EVP_EncryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key, buffer);  // buffer = IV

// Encrypt plaintext into buffer + 12
int len;
EVP_EncryptUpdate(ctx, buffer + 12, &len, plaintext, plaintext_len);

// Finalize
EVP_EncryptFinal_ex(ctx, buffer + 12 + len, &len);

// Get tag at buffer + 12 + plaintext_len
EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_GET_TAG, 16, buffer + 12 + plaintext_len);

EVP_CIPHER_CTX_free(ctx);
```

#### Step 4: Network Transmission
```c
// Raw socket transmission
struct iovec iov = {
    .iov_base = buffer,
    .iov_len = 12 + plaintext_len + 16
};
struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1 };
sendmsg(sockfd, &msg, 0);

// OR: TLS record layer encapsulation
// TLS adds its own headers around IV||ciphertext||tag:
// ┌──────┬────────┬──────────────┬────────────┐
// │ type │ version│  length      │   data     │
// │ 1B   │  2B    │    2B        │  variable  │
// └──────┴────────┴──────────────┴────────────┘
//       └── TLS record encapsulates IV||ciphertext||tag
```

### Network Layer

#### TCP Segment Structure
```
┌────────────────────────────────────────────────────────────────┐
│  TCP SEGMENT (example):                                         │
│  ┌────────────────────────────────────────────────────────┐    │
│  │  IP Header (20B) │ TCP Header (20B) │ PAYLOAD          │    │
│  │                  │                  │ ┌──────────────┐ │    │
│  │                  │                  │ │IV│CT│CT│TAG │ │    │
│  │                  │                  │ │12│..│..│ 16 │ │    │
│  │                  │                  │ └──────────────┘ │    │
│  └────────────────────────────────────────────────────────┘    │
│                                                                 │
│  MTU consideration:                                             │
│  - Standard MTU: 1500 bytes                                     │
│  - IP+TCP headers: 40 bytes                                     │
│  - Available for data: 1460 bytes                               │
│  - If IV||CT||TAG > 1460 → TCP fragmentation across packets    │
└────────────────────────────────────────────────────────────────┘
```

### Server Side (Decryption)

#### Step 1: Receive into Buffer
```c
// Receive encrypted message
size_t expected_len = 12 + max_ciphertext_len + 16;
uint8_t *buffer = malloc(expected_len);

ssize_t received_len = recv(sockfd, buffer, expected_len, 0);
if (received_len < 12 + 16) {
    return ERROR_MALFORMED;  // Minimum: IV + TAG
}
```

#### Step 2: Parse Lengths
```c
// Calculate field positions
size_t iv_len = 12;
size_t tag_len = 16;
size_t ciphertext_len = received_len - iv_len - tag_len;

// Pointers to each component
uint8_t *IV_ptr = buffer;
uint8_t *CT_ptr = buffer + 12;
uint8_t *TAG_ptr = buffer + received_len - 16;
```

#### Step 3: Verify-then-Decrypt (Constant-Time)
```c
EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
EVP_DecryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key, IV_ptr);

// Decrypt ciphertext
uint8_t *plaintext = malloc(ciphertext_len);
int len;
EVP_DecryptUpdate(ctx, plaintext, &len, CT_ptr, ciphertext_len);

// Set expected tag for verification
EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG, 16, TAG_ptr);

// Finalize and verify (constant-time comparison inside OpenSSL)
int ret = EVP_DecryptFinal_ex(ctx, plaintext + len, &len);
EVP_CIPHER_CTX_free(ctx);

if (ret <= 0) {
    // Tag verification failed - authentication error
    memset(plaintext, 0, ciphertext_len);  // Clear sensitive data
    free(plaintext);
    return ERROR_AUTHENTICATION_FAILED;
}

// Success - plaintext is authenticated and decrypted
```

## 4. Why IV Doesn't Need Encryption

### Security Analysis

```
┌─────────────────────────────────────────────────────────────────┐
│  SECURITY ANALYSIS: IV is PUBLIC                                │
├─────────────────────────────────────────────────────────────────┤
│                                                                  │
│  What IV provides:                                              │
│  ├── Uniqueness guarantee (nonce)                               │
│  ├── Prevents reuse of keystream                                │
│  └── Enables parallel encryption                                │
│                                                                  │
│  What IV does NOT need:                                         │
│  ├── Confidentiality (hiding IV gives no security benefit)      │
│  └── Integrity (tampering detected by failed tag verification)  │
│                                                                  │
│  ATTACK if IV repeats with same key:                            │
│                                                                  │
│  C1 = P1 ⊕ AES_K(IV||counter)                                   │
│  C2 = P2 ⊕ AES_K(IV||counter)  ← Same keystream!                │
│                                                                  │
│  C1 ⊕ C2 = P1 ⊕ P2  ──► Statistical recovery of plaintexts     │
│                                                                  │
└─────────────────────────────────────────────────────────────────┘
```

### IV Requirements

| Property | Requirement | Rationale |
|----------|-------------|-----------|
| **Uniqueness** | Must never repeat with same key | Prevents keystream reuse attacks |
| **Randomness** | Cryptographically secure random | Prevents prediction and collisions |
| **Secrecy** | NOT required | No security benefit from hiding IV |
| **Integrity** | Protected by AEAD tag | Any modification invalidates tag |

## 5. Protocol-Specific Implementations

### TLS 1.3 (AES-128-GCM)

```
┌────────────────────────────────────────────────────────────────┐
│  Record Layer:                                                  │
│  ┌──────┬──────────┬──────────┬──────────────────────────────┐ │
│  │type  │  version │  length  │  Nonce (8B explicit)         │ │
│  │0x17  │  0x0303  │   2B     │  [implicit IV from handshake]│ │
│  └──────┴──────────┴──────────┴──────────────────────────────┘ │
│                              │                                  │
│                              ▼                                  │
│  ┌──────────────────────────────────────────────────────────┐ │
│  │  Ciphertext (TLSCompressed || padding || MAC if needed)  │ │
│  └──────────────────────────────────────────────────────────┘ │
│                              │                                  │
│                              ▼                                  │
│  ┌──────────────────────────────────────────────────────────┐ │
│  │  Tag (16 bytes)                                          │ │
│  └──────────────────────────────────────────────────────────┘ │
│                                                                  │
│  Note: TLS 1.3 uses 96-bit IV split:                            │
│  - 32 bits implicit (from key derivation)                       │
│  - 64 bits explicit per-record sequence number                  │
└────────────────────────────────────────────────────────────────┘
```

### NaCl crypto_secretbox (XChaCha20-Poly1305)

```
[Nonce:24][Ciphertext:variable][Tag:16]

Longer nonce (192-bit) allows random generation without
collision risk, similar to AES-GCM with random IV
```

### Comparison Table

| Protocol | IV/NONCE Size | IV Location | IV Transmission |
|----------|---------------|-------------|-----------------|
| Raw AES-GCM | 12 bytes | Prepended | Explicit (12 bytes) |
| TLS 1.2/1.3 | 12 bytes (split) | 8 bytes explicit | Partial explicit (8 bytes) |
| SSH | 12 bytes | Prepended | Explicit |
| IPsec ESP | 8 bytes | Prepended | Explicit |
| NaCl/XChaCha | 24 bytes | Prepended | Explicit |

## 6. Memory Safety Considerations

### Buffer Overflow Prevention

#### Client Sending
```c
size_t plaintext_len = strlen(plaintext);
size_t total = 12 + plaintext_len + 16;

// Check for integer overflow
if (total < plaintext_len) {
    return ERROR_OVERFLOW;
}

// Check for maximum size
if (total > MAX_MESSAGE_SIZE) {
    return ERROR_MESSAGE_TOO_LARGE;
}

uint8_t *buffer = malloc(total);
```

#### Server Receiving
```c
// Minimum valid message: IV (12) + empty ciphertext (0) + TAG (16) = 28 bytes
if (received_len < 12 + 16) {
    return ERROR_MALFORMED;
}

size_t ciphertext_len = received_len - 12 - 16;

if (ciphertext_len > MAX_PLAINTEXT) {
    return ERROR_TOO_LARGE;
}

// Validate ciphertext_len doesn't overflow
if (ciphertext_len > received_len) {
    return ERROR_UNDERFLOW;
}
```

### Secure Memory Handling
```c
// Clear sensitive data after use
void secure_free(uint8_t *ptr, size_t len) {
    if (ptr) {
        memset(ptr, 0, len);  // Zero memory
        free(ptr);
    }
}

// Use for keys and plaintext
secure_free(key, key_len);
secure_free(plaintext, plaintext_len);
```

## 7. One-Pass GCM Optimization

### Streaming Processing

```
┌─────────────────────────────────────────────────────────────────┐
│  SINGLE-PASS GCM (why this format enables efficiency)           │
├─────────────────────────────────────────────────────────────────┤
│                                                                  │
│  While encrypting:                                               │
│                                                                  │
│  Block 1:  P1 ──► AES_K(counter+1) ──► C1 ──► GHASH update     │
│  Block 2:  P2 ──► AES_K(counter+2) ──► C2 ──► GHASH update     │
│  Block N:  PN ──► AES_K(counter+N) ──► CN ──► GHASH update     │
│                                                                  │
│  Final: GHASH ──► S ──► S ⊕ E(K,J0) ──► Tag                    │
│                                                                  │
│  ┌─────────────────────────────────────────────────────────┐    │
│  │ The IV is only needed at the START to initialize        │    │
│  │ counter and compute E(K,J0) for final tag               │    │
│  │                                                         │    │
│  │ By prepending IV, decryptor can:                        │    │
│  │ 1. Extract immediately                                  │    │
│  │ 2. Initialize GCM context                               │    │
│  │ 3. Stream-process ciphertext as it arrives              │    │
│  │    (no need to buffer entire message)                   │    │
│  └─────────────────────────────────────────────────────────┘    │
│                                                                  │
│  TAG-VERIFICATION REQUIREMENT:                                  │
│  └── Must receive ALL data before verifying tag                 │
│      (no streaming plaintext output until tag verified!)        │
│                                                                  │
└─────────────────────────────────────────────────────────────────┘
```

## 8. IV Management Strategies

### Method 1: Explicit Transmission (Most Common)

```
Client: Generate random IV → Send IV || ciphertext || tag
Server: Extract IV → Decrypt

Advantages:
- Simple implementation
- Works with stateless protocols
- No synchronization needed

Disadvantages:
- 12 bytes overhead per message
- Must use random IV (not sequential)
```

### Method 2: Implicit Sequence Numbers

```
IV = nonce || sequence_number

Both sides track sequence numbers independently
Saves bandwidth (no IV transmitted)

Advantages:
- No IV transmission overhead
- Deterministic
- Easy to detect missing/reordered messages

Disadvantages:
- Requires stateful protocol
- Sequence number must never overflow
- Reconnection requires careful handling
```

### Method 3: Protocol-Specific (TLS 1.3)

```
IV derivation from handshake:
- 32 bits implicit (from HKDF key expansion)
- 64 bits explicit per-record sequence

Per-record IV = fixed_IV XOR sequence_number
```

## 9. Complete Code Example

### Full Client-Server Example (C/OpenSSL)

```c
#include <openssl/evp.h>
#include <openssl/rand.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>

#define IV_LEN 12
#define TAG_LEN 16
#define KEY_LEN 32

// Encrypt and send
int encrypt_and_send(int sockfd, const uint8_t *key, 
                     const uint8_t *plaintext, size_t plaintext_len) {
    // Allocate buffer
    size_t total_len = IV_LEN + plaintext_len + TAG_LEN;
    uint8_t *buffer = malloc(total_len);
    if (!buffer) return -1;
    
    // Generate random IV
    if (RAND_bytes(buffer, IV_LEN) != 1) {
        free(buffer);
        return -1;
    }
    
    // Initialize encryption context
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    EVP_EncryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key, buffer);
    
    // Encrypt plaintext into buffer after IV
    int len;
    EVP_EncryptUpdate(ctx, buffer + IV_LEN, &len, plaintext, plaintext_len);
    EVP_EncryptFinal_ex(ctx, buffer + IV_LEN + len, &len);
    
    // Get authentication tag
    EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_GET_TAG, TAG_LEN, 
                        buffer + IV_LEN + plaintext_len);
    EVP_CIPHER_CTX_free(ctx);
    
    // Send: IV || ciphertext || tag
    ssize_t sent = send(sockfd, buffer, total_len, 0);
    
    // Clear sensitive buffer
    memset(buffer, 0, total_len);
    free(buffer);
    
    return (sent == total_len) ? 0 : -1;
}

// Receive and decrypt
int receive_and_decrypt(int sockfd, const uint8_t *key,
                        uint8_t **plaintext_out, size_t *plaintext_len_out,
                        size_t max_message_size) {
    // Receive into buffer
    uint8_t *buffer = malloc(max_message_size);
    ssize_t received = recv(sockfd, buffer, max_message_size, 0);
    
    if (received < IV_LEN + TAG_LEN) {
        free(buffer);
        return -1;  // Malformed message
    }
    
    size_t ciphertext_len = received - IV_LEN - TAG_LEN;
    
    // Initialize decryption context
    EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
    EVP_DecryptInit_ex(ctx, EVP_aes_256_gcm(), NULL, key, buffer);
    
    // Set expected tag for verification
    EVP_CIPHER_CTX_ctrl(ctx, EVP_CTRL_GCM_SET_TAG, TAG_LEN,
                        buffer + IV_LEN + ciphertext_len);
    
    // Allocate plaintext buffer
    uint8_t *plaintext = malloc(ciphertext_len);
    
    // Decrypt
    int len;
    EVP_DecryptUpdate(ctx, plaintext, &len, buffer + IV_LEN, ciphertext_len);
    
    // Verify tag (constant-time comparison inside OpenSSL)
    int ret = EVP_DecryptFinal_ex(ctx, plaintext + len, &len);
    EVP_CIPHER_CTX_free(ctx);
    
    // Clear receive buffer
    memset(buffer, 0, received);
    free(buffer);
    
    if (ret <= 0) {
        // Authentication failed
        memset(plaintext, 0, ciphertext_len);
        free(plaintext);
        return -1;
    }
    
    *plaintext_out = plaintext;
    *plaintext_len_out = ciphertext_len;
    return 0;
}
```

## 10. Security Checklist

### Implementation Requirements

- [ ] IV is exactly 12 bytes (96 bits) per NIST recommendation
- [ ] IV is cryptographically secure random (never repeated with same key)
- [ ] IV is transmitted in cleartext (no need for encryption)
- [ ] Tag is always 16 bytes for AES-GCM
- [ ] Tag verification uses constant-time comparison
- [ ] No plaintext is processed before tag verification
- [ ] Buffer sizes are validated to prevent overflows
- [ ] Keys are securely generated (256-bit for AES-256-GCM)
- [ ] Keys are cleared from memory after use
- [ ] Maximum message size is enforced

### Common Pitfalls to Avoid

1. **IV Reuse**: Never use the same IV with the same key
2. **Truncated Tags**: Always use full 16-byte tags
3. **Tag Verification Bypass**: Never skip or delay tag verification
4. **Timing Attacks**: Use constant-time comparison for tag verification
5. **Integer Overflow**: Check buffer size calculations
6. **Plaintext Release**: Don't output plaintext before tag verification

## References

1. NIST SP 800-38D - Recommendation for Block Cipher Modes of Operation: Galois/Counter Mode (GCM)
2. RFC 5288 - AES Galois Counter Mode (GCM) Cipher Suites for TLS
3. RFC 8439 - ChaCha20 and Poly1305 for IETF Protocols
4. OpenSSL Documentation - EVP Authenticated Encryption
5. The Cryptographic Doom Principle (Moxie Marlinspike)

## Summary

The `IV || ciphertext || tag` format is the standard for AES-GCM transmission because:

1. **Sequential Processing**: Single-pass encryption/decryption without seeking
2. **Efficient Parsing**: No length-prefixed fields, minimal overhead
3. **Streaming Support**: Can process as data arrives (except final tag verification)
4. **NIST Compliant**: Follows SP 800-38D recommendations
5. **Security**: IV is public by design, tag provides authentication

Total overhead: **28 bytes minimum** (12 byte IV + 16 byte tag) regardless of message size.