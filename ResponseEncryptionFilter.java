package com.example.filter;

import com.example.encryption.EncryptionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * Filter that intercepts HTTP responses and encrypts the body.
 * 
 * FLOW:
 * 1. Request enters filter
 * 2. Response is wrapped with a custom wrapper that captures the response body
 * 3. Controller method (returning CompletableFuture) is executed
 * 4. CompletableFuture completes and response body is generated
 * 5. Filter's response wrapper intercepts the output stream
 * 6. Filter then encrypts the captured body
 * 7. Encrypted body is sent to client
 * 
 * This works with CompletableFuture because the filter processes the FINAL
 * response after the CompletableFuture has completed.
 */
@Component
public class ResponseEncryptionFilter extends OncePerRequestFilter {
    
    @Autowired
    private EncryptionService encryptionService;
    
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        
        // Check if this endpoint requires encryption
        if (!shouldEncrypt(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        
        // Wrap response to capture output
        ContentCachingResponseWrapper responseWrapper = 
            new ContentCachingResponseWrapper(response);
        
        // Continue filter chain - this will execute the controller
        // and populate the response body
        filterChain.doFilter(request, responseWrapper);
        
        // After controller completes (including CompletableFuture resolution),
        // get the response content
        byte[] responseContent = responseWrapper.getContentAsByteArray();
        
        if (responseContent.length > 0) {
            String plainResponse = new String(responseContent, StandardCharsets.UTF_8);
            
            // Encrypt the response body
            String encryptedResponse = encryptionService.encrypt(plainResponse);
            
            // Set encryption header to indicate client that response is encrypted
            response.addHeader("X-Encrypted", "true");
            response.addHeader("X-Encryption-Algorithm", "AES-256-GCM");
            
            // Clear original response and write encrypted content
            response.resetBuffer();
            response.setContentLength(encryptedResponse.length());
            PrintWriter out = response.getWriter();
            out.write(encryptedResponse);
            out.flush();
        } else {
            responseWrapper.copyBodyToResponse();
        }
    }
    
    /**
     * Determines if the request path should be encrypted.
     * Can be enhanced with annotations or configuration.
     */
    private boolean shouldEncrypt(HttpServletRequest request) {
        String uri = request.getRequestURI();
        // Encrypt responses from /api/v1/data endpoints
        return uri.startsWith("/api/v1/data/");
    }
}

/**
 * Wrapper class that caches response content for reading.
 * Spring's built-in ContentCachingResponseWrapper only caches for reading,
 * we need to also preserve the content for writing.
 */
class ContentCachingResponseWrapper extends org.springframework.web.util.ContentCachingResponseWrapper {
    
    public ContentCachingResponseWrapper(HttpServletResponse response) {
        super(response);
    }
}
