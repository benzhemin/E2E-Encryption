package com.example.client;

import com.example.encryption.EncryptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

/**
 * Client-side interceptor that decrypts encrypted responses from the server.
 * 
 * FLOW (Client perspective):
 * 1. Client sends HTTP request via RestTemplate
 * 2. Interceptor is invoked before sending (can add auth headers, etc.)
 * 3. Request is sent to server
 * 4. Server processes request (including CompletableFuture completion)
 * 5. Server response is encrypted by ResponseEncryptionFilter
 * 6. Response with encrypted body comes back to client
 * 7. Interceptor's response processing intercepts the encrypted body
 * 8. Interceptor decrypts the body
 * 9. Decrypted body is returned to client code
 * 
 * This allows transparent decryption at the client level.
 */
@Component
public class RequestDecryptionInterceptor implements ClientHttpRequestInterceptor {
    
    @Autowired
    private EncryptionService encryptionService;
    
    @Override
    public ClientHttpResponse intercept(HttpRequest request,
                                       byte[] body,
                                       ClientHttpRequestExecution execution) throws IOException {
        
        // Execute the request
        ClientHttpResponse response = execution.execute(request, body);
        
        // Check if response is encrypted
        String encryptionHeader = response.getHeaders().getFirst("X-Encrypted");
        
        if ("true".equals(encryptionHeader)) {
            // Response is encrypted - wrap it with a decrypting wrapper
            return new DecryptingClientHttpResponse(response, encryptionService);
        }
        
        return response;
    }
}

/**
 * Wrapper for ClientHttpResponse that decrypts the body on-the-fly.
 */
class DecryptingClientHttpResponse implements ClientHttpResponse {
    
    private ClientHttpResponse delegate;
    private EncryptionService encryptionService;
    private byte[] decryptedBody;
    
    public DecryptingClientHttpResponse(ClientHttpResponse delegate,
                                       EncryptionService encryptionService) {
        this.delegate = delegate;
        this.encryptionService = encryptionService;
    }
    
    /**
     * Intercepts getBody() to return decrypted content.
     */
    @Override
    public java.io.InputStream getBody() throws IOException {
        if (decryptedBody == null) {
            // Read encrypted response body
            String encryptedBody = readBody(delegate.getBody());
            
            // Decrypt it
            String decryptedContent = encryptionService.decrypt(encryptedBody);
            
            // Convert back to bytes
            decryptedBody = decryptedContent.getBytes(StandardCharsets.UTF_8);
        }
        
        return new java.io.ByteArrayInputStream(decryptedBody);
    }
    
    /**
     * Helper to read response body from input stream.
     */
    private String readBody(java.io.InputStream inputStream) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            return reader.lines().collect(Collectors.joining("\n"));
        }
    }
    
    // Delegate all other methods
    @Override
    public org.springframework.http.HttpStatus getStatusCode() throws IOException {
        return delegate.getStatusCode();
    }
    
    @Override
    public int getRawStatusCode() throws IOException {
        return delegate.getRawStatusCode();
    }
    
    @Override
    public String getStatusText() throws IOException {
        return delegate.getStatusText();
    }
    
    @Override
    public void close() {
        delegate.close();
    }
    
    @Override
    public org.springframework.http.HttpHeaders getHeaders() {
        return delegate.getHeaders();
    }
}

/**
 * Configuration to register the interceptor with RestTemplate.
 */
@org.springframework.context.annotation.Configuration
class RestTemplateConfig {
    
    @org.springframework.context.annotation.Bean
    public org.springframework.web.client.RestTemplate restTemplate(
            RequestDecryptionInterceptor decryptionInterceptor) {
        
        org.springframework.web.client.RestTemplate restTemplate =
            new org.springframework.web.client.RestTemplate();
        
        restTemplate.getInterceptors().add(decryptionInterceptor);
        
        return restTemplate;
    }
}
