package com.example.service;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import java.util.concurrent.CompletableFuture;

/**
 * Service that provides async operations returning CompletableFuture.
 * These are invoked by the controller methods.
 */
@Service
public class DataService {
    
    /**
     * Async method that fetches data from a source (DB, API, etc.)
     * Returns CompletableFuture to allow non-blocking execution.
     * 
     * When the controller calls this, it gets back a CompletableFuture
     * that will be resolved later, allowing the request thread to be released.
     */
    @Async
    public CompletableFuture<String> fetchDataAsync(String id) {
        try {
            // Simulate async work (DB query, API call, etc.)
            Thread.sleep(1000);
            
            String data = "Data for ID: " + id;
            
            // Return completed future with the result
            return CompletableFuture.completedFuture(data);
        } catch (InterruptedException e) {
            // Return failed future if exception occurs
            return CompletableFuture.failedFuture(e);
        }
    }
    
    /**
     * Async validation method.
     */
    @Async
    public CompletableFuture<Object> validateAsync(Object request) {
        try {
            Thread.sleep(500);
            // Validation logic here
            return CompletableFuture.completedFuture(request);
        } catch (InterruptedException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
    
    /**
     * Async processing method that depends on validation.
     */
    @Async
    public CompletableFuture<String> processAsync(Object validated) {
        try {
            Thread.sleep(800);
            String result = "Processed: " + validated.toString();
            return CompletableFuture.completedFuture(result);
        } catch (InterruptedException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
    
    /**
     * Async metadata fetch.
     */
    @Async
    public CompletableFuture<String> fetchMetadataAsync(String id) {
        try {
            Thread.sleep(700);
            String metadata = "Metadata for ID: " + id;
            return CompletableFuture.completedFuture(metadata);
        } catch (InterruptedException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
