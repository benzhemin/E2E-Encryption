package com.example.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.concurrent.CompletableFuture;
import com.example.service.DataService;
import com.example.encryption.EncryptionService;

/**
 * Controller that demonstrates CompletableFuture usage with async response handling.
 * The response will be encrypted by a filter after completion.
 */
@RestController
@RequestMapping("/api/v1/data")
public class CompletableFutureController {
    
    @Autowired
    private DataService dataService;
    
    @Autowired
    private EncryptionService encryptionService;
    
    /**
     * Returns a CompletableFuture that completes with encrypted data.
     * Flow: Request -> Controller returns CompletableFuture -> 
     *       Service processes async -> Response interceptor encrypts -> Client receives encrypted response
     */
    @GetMapping("/async/{id}")
    public CompletableFuture<ResponseEntity<String>> getAsyncData(@PathVariable String id) {
        // CompletableFuture is returned immediately - request handling is deferred
        return dataService.fetchDataAsync(id)
            .thenApply(data -> {
                // Data processing happens when future completes
                return ResponseEntity.ok(data);
            })
            .exceptionally(ex -> {
                // Exception handling for async operation
                return ResponseEntity.badRequest().build();
            });
    }
    
    /**
     * More complex example with chained CompletableFutures.
     * Demonstrates multi-step async processing before response.
     */
    @PostMapping("/process")
    public CompletableFuture<ResponseEntity<ProcessResponse>> processData(
            @RequestBody DataRequest request) {
        
        return dataService.validateAsync(request)
            .thenCompose(validated -> {
                // Chain another async operation
                return dataService.processAsync(validated);
            })
            .thenApply(result -> {
                // Transform result to response
                ProcessResponse response = new ProcessResponse();
                response.setData(result);
                response.setStatus("SUCCESS");
                return ResponseEntity.ok(response);
            })
            .exceptionally(ex -> {
                // Handle any exception in the chain
                return ResponseEntity.status(500)
                    .body(new ProcessResponse("ERROR", ex.getMessage()));
            });
    }
    
    /**
     * Example with explicit encryption before returning.
     * This shows manual encryption within the controller flow.
     */
    @GetMapping("/secure/{id}")
    public CompletableFuture<ResponseEntity<EncryptedResponse>> getSecureData(
            @PathVariable String id) {
        
        return dataService.fetchDataAsync(id)
            .thenApply(plainData -> {
                // Encrypt data before returning
                String encryptedData = encryptionService.encrypt(plainData);
                EncryptedResponse response = new EncryptedResponse();
                response.setEncryptedData(encryptedData);
                response.setAlgorithm("AES-256-GCM");
                return ResponseEntity.ok(response);
            });
    }
    
    /**
     * Demonstrates combining multiple async operations before response.
     */
    @GetMapping("/combined/{id}")
    public CompletableFuture<ResponseEntity<CombinedResponse>> getCombinedData(
            @PathVariable String id) {
        
        CompletableFuture<String> data1 = dataService.fetchDataAsync(id);
        CompletableFuture<String> data2 = dataService.fetchMetadataAsync(id);
        
        return CompletableFuture.allOf(data1, data2)
            .thenApply(v -> {
                CombinedResponse response = new CombinedResponse();
                response.setData(data1.join());
                response.setMetadata(data2.join());
                return ResponseEntity.ok(response);
            });
    }
}

// Supporting classes
class DataRequest {
    private String data;
    public String getData() { return data; }
    public void setData(String data) { this.data = data; }
}

class ProcessResponse {
    private String data;
    private String status;
    
    public ProcessResponse() {}
    public ProcessResponse(String status, String data) {
        this.status = status;
        this.data = data;
    }
    
    public String getData() { return data; }
    public void setData(String data) { this.data = data; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}

class EncryptedResponse {
    private String encryptedData;
    private String algorithm;
    
    public String getEncryptedData() { return encryptedData; }
    public void setEncryptedData(String encryptedData) { this.encryptedData = encryptedData; }
    public String getAlgorithm() { return algorithm; }
    public void setAlgorithm(String algorithm) { this.algorithm = algorithm; }
}

class CombinedResponse {
    private String data;
    private String metadata;
    
    public String getData() { return data; }
    public void setData(String data) { this.data = data; }
    public String getMetadata() { return metadata; }
    public void setMetadata(String metadata) { this.metadata = metadata; }
}
