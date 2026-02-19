package com.example.interceptor;

import com.example.encryption.EncryptionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Interceptor that processes responses after the controller method returns.
 * 
 * FLOW WITH COMPLETABLEFUTURE:
 * 1. preHandle() - Before controller execution (not useful for async)
 * 2. Controller returns CompletableFuture<ResponseEntity>
 * 3. CompletableFuture is sent to Spring's response writer
 * 4. Spring waits for CompletableFuture to complete
 * 5. postHandle() - After CompletableFuture completes, can modify response
 * 6. Response is serialized to client
 * 
 * NOTE: postHandle() is called AFTER CompletableFuture resolution but BEFORE
 * the response is serialized, allowing us to intercept and modify.
 */
@Component
public class ResponseInterceptor implements HandlerInterceptor {
    
    @Autowired
    private EncryptionService encryptionService;
    
    private ObjectMapper objectMapper = new ObjectMapper();
    
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        // Not useful for async - CompletableFuture not yet executed
        request.setAttribute("encryptResponse", shouldEncrypt(request));
        return true;
    }
    
    @Override
    public void postHandle(HttpServletRequest request, HttpServletResponse response,
                          Object handler, ModelAndView modelAndView) throws Exception {
        // This is called after CompletableFuture completes
        // However, response body is not easily accessible here
        // Better to use Filter for response body modification
    }
    
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) throws Exception {
        // Called after response is written - too late to modify body
        if (ex != null) {
            // Handle exceptions from async processing
            response.addHeader("X-Processing-Error", "true");
        }
    }
}

/**
 * Alternative: Using ResponseBodyAdvice for intercepting and modifying response bodies.
 * This works better with CompletableFuture.
 */
@Component
class ResponseEncryptionAdvice implements org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice {
    
    @Autowired
    private EncryptionService encryptionService;
    
    private ObjectMapper objectMapper = new ObjectMapper();
    
    @Override
    public boolean supports(org.springframework.core.MethodParameter returnType,
                           Class converterType) {
        // Apply to endpoints that return CompletableFuture or encrypted responses
        return returnType.getParameterType().getName()
            .contains("CompletableFuture") ||
            returnType.hasMethodAnnotation(EncryptResponse.class);
    }
    
    @Override
    public Object beforeBodyWrite(Object body, org.springframework.core.MethodParameter returnType,
                                 org.springframework.http.MediaType selectedContentType,
                                 Class selectedConverterType,
                                 org.springframework.http.server.ServerHttpRequest request,
                                 org.springframework.http.server.ServerHttpResponse response) {
        
        if (body == null) {
            return null;
        }
        
        try {
            // Check if encryption is required
            if (shouldEncrypt((HttpServletRequest) request)) {
                // Convert body to JSON string
                String jsonBody = objectMapper.writeValueAsString(body);
                
                // Encrypt the JSON body
                String encrypted = encryptionService.encrypt(jsonBody);
                
                // Add encryption headers
                response.getHeaders().add("X-Encrypted", "true");
                response.getHeaders().add("X-Encryption-Algorithm", "AES-256-GCM");
                
                // Return encrypted string instead of object
                return encrypted;
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to encrypt response", e);
        }
        
        return body;
    }
    
    private boolean shouldEncrypt(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.contains("/secure/") || uri.contains("/encrypted/");
    }
}

/**
 * Annotation to mark responses that should be encrypted.
 */
@interface EncryptResponse {
}
