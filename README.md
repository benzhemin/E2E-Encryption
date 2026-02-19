# Spring Boot CompletableFuture with Encryption/Decryption

Complete examples and documentation for building a Spring Boot REST API that returns `CompletableFuture` responses encrypted with AES-256-GCM and handles transparent decryption at the client level.

## Overview

This project demonstrates a production-ready pattern for:

1. **Async Controllers** - REST endpoints that return `CompletableFuture` for non-blocking request handling
2. **Automatic Encryption** - Responses encrypted via Servlet Filter or ResponseBodyAdvice
3. **Transparent Decryption** - Client-side HTTP interceptor that automatically decrypts responses
4. **AES-256-GCM Encryption** - Modern authenticated encryption with built-in tamper detection

## Architecture

```
┌─────────────┐
│   Client    │
└──────┬──────┘
       │ HTTP Request
       ▼
┌─────────────────────────────────────────┐
│   Spring Boot Application               │
├─────────────────────────────────────────┤
│  RequestDecryptionInterceptor (Client)  │  ◄── Decrypts responses
├─────────────────────────────────────────┤
│  ResponseEncryptionFilter               │  ◄── Encrypts responses
├─────────────────────────────────────────┤
│  @RestController                        │  ◄── Returns CompletableFuture
│  @GetMapping("/api/v1/data/{id}")      │
│  public CompletableFuture<Response>{}   │
├─────────────────────────────────────────┤
│  DataService                            │  ◄── Async operations
│  @Async                                 │
│  public CompletableFuture<String>{}     │
├─────────────────────────────────────────┤
│  EncryptionService                      │  ◄── AES-256-GCM encryption
│  encrypt(plaintext) → ciphertext        │
│  decrypt(ciphertext) → plaintext        │
└─────────────────────────────────────────┘
       ▲
       │ HTTP Response (Encrypted)
       │
```

## Files Overview

### Core Implementation Files

| File | Purpose |
|------|---------|
| `CompletableFutureController.java` | REST controllers returning CompletableFuture with different patterns |
| `EncryptionService.java` | AES-256-GCM encryption/decryption implementation |
| `ResponseEncryptionFilter.java` | Servlet filter that encrypts response bodies |
| `ResponseInterceptor.java` | HandlerInterceptor and ResponseBodyAdvice implementations |
| `RequestDecryptionInterceptor.java` | Client-side interceptor for transparent decryption |
| `DataService.java` | Async service methods returning CompletableFuture |

### Documentation

| File | Purpose |
|------|---------|
| `FLOW_EXPLANATION.md` | Detailed flow diagrams and explanations |
| `IntegrationTests.java` | Comprehensive test suite |
| `README.md` | This file |

## Key Components

### 1. CompletableFuture Controllers

**Location:** `CompletableFutureController.java`

Basic example:
```java
@GetMapping("/api/v1/data/{id}")
public CompletableFuture<ResponseEntity<String>> getAsyncData(@PathVariable String id) {
    return dataService.fetchDataAsync(id)
        .thenApply(data -> ResponseEntity.ok(data))
        .exceptionally(ex -> ResponseEntity.badRequest().build());
}
```

**Flow:**
1. Controller returns `CompletableFuture` immediately
2. Request thread is released to thread pool
3. Async operation runs in separate thread
4. When complete, response is serialized to JSON
5. Filter encrypts the JSON response body
6. Encrypted response sent to client

### 2. Encryption Service

**Location:** `EncryptionService.java`

Uses AES-256 in GCM (Galois/Counter Mode):

```java
// Encryption
String encrypted = encryptionService.encrypt("Hello, World!");
// Output: "aBc123DefGhIJKL...xyz==" (Base64 encoded)

// Decryption  
String decrypted = encryptionService.decrypt(encrypted);
// Output: "Hello, World!"
```

**Security Features:**
- AES-256 encryption (256-bit key)
- GCM mode with 12-byte random nonce (IV)
- 128-bit authentication tag (prevents tampering)
- Each encryption produces different ciphertext (due to random nonce)

### 3. Response Encryption Filter

**Location:** `ResponseEncryptionFilter.java`

Intercepts HTTP responses and encrypts the body:

```java
@Component
public class ResponseEncryptionFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) {
        // Wrap response
        ContentCachingResponseWrapper wrapper = 
            new ContentCachingResponseWrapper(response);
        
        // Execute controller (CompletableFuture completes here)
        filterChain.doFilter(request, wrapper);
        
        // Encrypt response body
        byte[] content = wrapper.getContentAsByteArray();
        String plainResponse = new String(content);
        String encrypted = encryptionService.encrypt(plainResponse);
        
        // Write encrypted response
        response.addHeader("X-Encrypted", "true");
        response.getWriter().write(encrypted);
    }
}
```

### 4. Client-Side Decryption Interceptor

**Location:** `RequestDecryptionInterceptor.java`

Automatically decrypts responses from server:

```java
@Component
public class RequestDecryptionInterceptor implements ClientHttpRequestInterceptor {
    @Override
    public ClientHttpResponse intercept(HttpRequest request,
                                       byte[] body,
                                       ClientHttpRequestExecution execution) {
        // Execute request
        ClientHttpResponse response = execution.execute(request, body);
        
        // Check if encrypted
        if ("true".equals(response.getHeaders().getFirst("X-Encrypted"))) {
            // Wrap with decrypting wrapper
            return new DecryptingClientHttpResponse(response, encryptionService);
        }
        
        return response;
    }
}
```

**Client Code:**
```java
// Transparent decryption - no extra code needed
String data = restTemplate.getForObject(
    "http://localhost:8080/api/v1/data/123",
    String.class
);
// Data is automatically decrypted by interceptor
```

## Complete Flow Walkthrough

### Server-Side Request Processing

```
T=0ms:    Client sends: GET /api/v1/data/123

T=1ms:    ResponseEncryptionFilter.doFilterInternal()
          - Wraps response with ContentCachingResponseWrapper
          - Calls filterChain.doFilter()

T=2ms:    CompletableFutureController.getAsyncData()
          - Calls dataService.fetchDataAsync("123")
          - Returns CompletableFuture<ResponseEntity>
          - Request thread is released (VERY IMPORTANT)

T=3ms:    Request thread goes back to thread pool
          Different async thread now processes the CompletableFuture

T=1003ms: DataService.fetchDataAsync() completes
          - Data fetched: "Data for ID: 123"
          - CompletableFuture.completedFuture(data) returned

T=1004ms: Spring's response writer detects CompletableFuture completion
          - Calls thenApply() transformation
          - Creates ResponseEntity<String>

T=1005ms: Jackson serializes ResponseEntity to JSON
          - Serialized body: "Data for ID: 123"

T=1006ms: Spring writes JSON to response wrapper
          - Body available in wrapper buffer

T=1007ms: ResponseEncryptionFilter.doFilterInternal() resumes
          - Gets response content from wrapper
          - Content: "Data for ID: 123"

T=1008ms: EncryptionService.encrypt() called
          - Generate 12-byte random nonce
          - Encrypt with AES-256-GCM
          - Output: Base64 encoded [nonce + ciphertext + tag]
          - Result: "aBc123+/xyz...=="

T=1009ms: Filter adds encryption headers
          - X-Encrypted: true
          - X-Encryption-Algorithm: AES-256-GCM

T=1010ms: Filter writes encrypted response to client
          - Content-Type: text/plain
          - Body: "aBc123+/xyz...=="
```

### Client-Side Response Processing

```
T=1015ms: Client receives encrypted response
          - Headers: X-Encrypted: true
          - Body: "aBc123+/xyz...==" (Base64)

T=1016ms: RequestDecryptionInterceptor.intercept() processes response

T=1017ms: Interceptor checks X-Encrypted header
          - Found: true
          - Wraps response in DecryptingClientHttpResponse

T=1018ms: Application code calls:
          String data = restTemplate.getForObject(url, String.class);

T=1019ms: Jackson deserializer needs response body
          - Calls DecryptingClientHttpResponse.getBody()

T=1020ms: DecryptingClientHttpResponse.getBody()
          - Reads encrypted body: "aBc123+/xyz...=="
          - Calls EncryptionService.decrypt()

T=1021ms: EncryptionService.decrypt()
          - Base64 decode: get [nonce + ciphertext + tag]
          - Extract nonce (first 12 bytes)
          - Extract ciphertext+tag (remaining)
          - Initialize AES-256-GCM with nonce
          - Decrypt: cipher.doFinal(cipherText)
          - Verify authentication tag
          - Output: "Data for ID: 123"

T=1022ms: Returns decrypted plaintext to Jackson
          - Plaintext: "Data for ID: 123"

T=1023ms: Jackson deserializes String from plaintext
          - Result: "Data for ID: 123"

T=1024ms: Application receives:
          data = "Data for ID: 123"
```

## Encryption Details

### Encryption Process

```
Input: "Hello, World!"

1. Generate Random Nonce
   - Create 12 random bytes (128-bit IV)
   - nonce = [0xA1, 0xB2, 0xC3, ...]

2. Initialize Cipher
   - Algorithm: AES/GCM/NoPadding
   - Mode: GCM (Galois/Counter Mode)
   - Key: 256-bit secret key
   - IV: nonce
   - Tag length: 128 bits

3. Encrypt
   - plainBytes = "Hello, World!".getBytes()
   - cipherText = cipher.doFinal(plainBytes)
   - Result includes: ciphertext + 16-byte authentication tag

4. Combine
   - output = [nonce(12) + ciphertext + tag(16)]
   - Encode as Base64

Output: "aBc123DefGhIJKL...xyz==" (Base64 string)
```

### Decryption Process

```
Input: "aBc123DefGhIJKL...xyz==" (Base64)

1. Base64 Decode
   - decodedData = [nonce(12) + ciphertext + tag(16)]

2. Extract Components
   - nonce = first 12 bytes: [0xA1, 0xB2, 0xC3, ...]
   - ciphertext = remaining bytes

3. Initialize Cipher
   - Algorithm: AES/GCM/NoPadding
   - Key: same 256-bit secret key
   - IV: extracted nonce
   - Tag length: 128 bits

4. Decrypt & Verify
   - plainText = cipher.doFinal(cipherText)
   - GCM mode automatically verifies tag
   - If tag invalid → exception (tamper detected)

Output: "Hello, World!"
```

## Security Properties

1. **Confidentiality**: AES-256 encryption protects data content
2. **Authenticity**: GCM tag proves data was not modified
3. **Randomness**: Unique nonce per encryption ensures different ciphertexts
4. **Key Security**: Uses secure random key generation

## Configuration

### Enable Async Processing

```java
@Configuration
@EnableAsync
public class AsyncConfig {
    @Bean(name = "taskExecutor")
    public Executor taskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(5);
        executor.setMaxPoolSize(10);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("async-");
        executor.initialize();
        return executor;
    }
}
```

### Register Client-Side Interceptor

```java
@Configuration
public class RestTemplateConfig {
    @Bean
    public RestTemplate restTemplate(RequestDecryptionInterceptor interceptor) {
        RestTemplate template = new RestTemplate();
        template.getInterceptors().add(interceptor);
        return template;
    }
}
```

## Usage Examples

### Server: Return Encrypted Data

```java
@RestController
@RequestMapping("/api/v1/data")
public class DataController {
    
    @GetMapping("/{id}")
    public CompletableFuture<ResponseEntity<String>> getData(
            @PathVariable String id) {
        // Returns CompletableFuture
        return dataService.fetchDataAsync(id)
            .thenApply(data -> ResponseEntity.ok(data));
    }
}
```

### Client: Consume Encrypted API

```java
@Service
public class DataClient {
    
    @Autowired
    private RestTemplate restTemplate; // Has decryption interceptor
    
    public String fetchData(String id) {
        // Automatic decryption happens transparently
        return restTemplate.getForObject(
            "http://api.example.com/api/v1/data/" + id,
            String.class
        );
    }
}
```

## Testing

### Unit Test: Encryption/Decryption

```java
@Test
public void testEncryption() {
    String plaintext = "Secret Data";
    String encrypted = encryptionService.encrypt(plaintext);
    String decrypted = encryptionService.decrypt(encrypted);
    
    assertThat(decrypted).isEqualTo(plaintext);
}
```

### Integration Test: Full Flow

```java
@Test
@SpringBootTest
public void testAsyncWithEncryption() throws Exception {
    MvcResult result = mockMvc.perform(get("/api/v1/data/123"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Encrypted", "true"))
        .andReturn();
    
    String encrypted = result.getResponse().getContentAsString();
    String decrypted = encryptionService.decrypt(encrypted);
    
    assertThat(decrypted).contains("Data for ID: 123");
}
```

See `IntegrationTests.java` for complete test suite.

## Performance Considerations

1. **Thread Pool**: Async requests don't block threads, better resource utilization
2. **Encryption Overhead**: AES-256-GCM is very fast (hardware acceleration on modern CPUs)
3. **Response Caching**: Filter caches response body - acceptable for most APIs
4. **Key Management**: Store keys in secure key store (not in code)

## Common Patterns

### Pattern 1: Simple Async Data Fetch

```java
@GetMapping("/data/{id}")
public CompletableFuture<ResponseEntity<String>> getData(@PathVariable String id) {
    return service.fetchAsync(id)
        .thenApply(ResponseEntity::ok);
}
```

### Pattern 2: Chained Async Operations

```java
@PostMapping("/process")
public CompletableFuture<ResponseEntity<Result>> process(@RequestBody Input input) {
    return service.validateAsync(input)
        .thenCompose(validated -> service.processAsync(validated))
        .thenApply(result -> ResponseEntity.ok(result));
}
```

### Pattern 3: Parallel Async Operations

```java
@GetMapping("/combined/{id}")
public CompletableFuture<ResponseEntity<Combined>> getCombined(@PathVariable String id) {
    CompletableFuture<Data> data = service.fetchDataAsync(id);
    CompletableFuture<Meta> meta = service.fetchMetaAsync(id);
    
    return CompletableFuture.allOf(data, meta)
        .thenApply(v -> new Combined(data.join(), meta.join()))
        .thenApply(ResponseEntity::ok);
}
```

## Troubleshooting

### Problem: Response not encrypted

**Solution**: Verify filter is registered and path matches `shouldEncrypt()` condition.

### Problem: Client can't decrypt

**Solution**: Ensure both client and server use same encryption key.

### Problem: Performance degradation

**Solution**: Check if response body is very large - encryption/decryption may be slow.

### Problem: "Decryption failed" exception

**Solution**: Response was modified in transit or encrypted with different key.

## Production Checklist

- [ ] Use secure key management (KeyStore, HSM, or external vault)
- [ ] Don't hardcode keys in source code
- [ ] Use HTTPS/TLS for additional transport security
- [ ] Monitor encryption/decryption performance
- [ ] Log encryption errors (but not keys or plaintext)
- [ ] Rotate encryption keys periodically
- [ ] Test with actual production data volume
- [ ] Set appropriate thread pool sizes
- [ ] Add request/response size limits
- [ ] Implement rate limiting
- [ ] Use secured key distribution mechanism

## References

- [AES-GCM Mode](https://en.wikipedia.org/wiki/Galois/Counter_Mode)
- [Spring CompletableFuture Support](https://spring.io/blog/2016/04/04/springone-2gx-2015-replay-servlet-async-support)
- [Spring Security Crypto](https://spring.io/projects/spring-security)
- [Java Cryptography Architecture](https://docs.oracle.com/en/java/javase/17/security/java-cryptography-architecture-jca-reference-guide.html)

## License

MIT

---

**Last Updated:** 2024

For detailed flow diagrams and technical explanations, see `FLOW_EXPLANATION.md`.
