package com.example.test;

import com.example.encryption.EncryptionService;
import com.example.service.DataService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests demonstrating the complete CompletableFuture + Encryption flow.
 */
@SpringBootTest
@AutoConfigureMockMvc
public class IntegrationTests {
    
    @Autowired
    private MockMvc mockMvc;
    
    @Autowired
    private EncryptionService encryptionService;
    
    @Autowired
    private DataService dataService;
    
    /**
     * Test 1: Verify basic encryption/decryption works
     */
    @Test
    public void testEncryptionDecryption() {
        // Given
        String plaintext = "Hello, World!";
        
        // When
        String encrypted = encryptionService.encrypt(plaintext);
        String decrypted = encryptionService.decrypt(encrypted);
        
        // Then
        assertThat(encrypted).isNotEqualTo(plaintext);
        assertThat(decrypted).isEqualTo(plaintext);
    }
    
    /**
     * Test 2: Verify same plaintext produces different ciphertexts (due to random nonce)
     */
    @Test
    public void testEncryptionUsesDifferentNonce() {
        // Given
        String plaintext = "Same Data";
        
        // When
        String encrypted1 = encryptionService.encrypt(plaintext);
        String encrypted2 = encryptionService.encrypt(plaintext);
        
        // Then - Different ciphertexts due to random nonce
        assertThat(encrypted1).isNotEqualTo(encrypted2);
        
        // But both decrypt to same plaintext
        assertThat(encryptionService.decrypt(encrypted1))
            .isEqualTo(encryptionService.decrypt(encrypted2))
            .isEqualTo(plaintext);
    }
    
    /**
     * Test 3: Test async data endpoint that returns CompletableFuture
     * Verifies response is encrypted
     */
    @Test
    public void testAsyncDataEndpointWithEncryption() throws Exception {
        // When
        MvcResult result = mockMvc.perform(get("/api/v1/data/123"))
            .andExpect(status().isOk())
            .andExpect(header().exists("X-Encrypted"))
            .andExpect(header().string("X-Encrypted", "true"))
            .andExpect(header().string("X-Encryption-Algorithm", "AES-256-GCM"))
            .andReturn();
        
        // Then
        String encryptedBody = result.getResponse().getContentAsString();
        String decryptedBody = encryptionService.decrypt(encryptedBody);
        
        assertThat(decryptedBody).contains("Data for ID: 123");
    }
    
    /**
     * Test 4: Test that response body is actually encrypted (not plain)
     */
    @Test
    public void testResponseBodyIsEncrypted() throws Exception {
        // When
        MvcResult result = mockMvc.perform(get("/api/v1/data/456"))
            .andExpect(status().isOk())
            .andReturn();
        
        // Then
        String encryptedBody = result.getResponse().getContentAsString();
        
        // Should be Base64 encoded (encrypted data)
        assertThat(encryptedBody).matches("[A-Za-z0-9+/=]+");
        
        // Should not contain original data
        assertThat(encryptedBody).doesNotContain("456");
        
        // But should decrypt properly
        String decrypted = encryptionService.decrypt(encryptedBody);
        assertThat(decrypted).contains("456");
    }
    
    /**
     * Test 5: Test async processing endpoint with chained CompletableFutures
     */
    @Test
    public void testAsyncProcessingEndpoint() throws Exception {
        // Given
        String requestBody = "{\"data\": \"test input\"}";
        
        // When
        MvcResult result = mockMvc.perform(
            post("/api/v1/data/process")
                .contentType("application/json")
                .content(requestBody))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Encrypted", "true"))
            .andReturn();
        
        // Then
        String encryptedBody = result.getResponse().getContentAsString();
        String decryptedBody = encryptionService.decrypt(encryptedBody);
        
        assertThat(decryptedBody).contains("SUCCESS");
        assertThat(decryptedBody).contains("Processed:");
    }
    
    /**
     * Test 6: Test secure endpoint with explicit encryption in controller
     */
    @Test
    public void testSecureEndpointWithControllerEncryption() throws Exception {
        // When
        MvcResult result = mockMvc.perform(get("/api/v1/data/secure/789"))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Encryption-Algorithm", "AES-256-GCM"))
            .andReturn();
        
        // Then
        String encryptedResponse = result.getResponse().getContentAsString();
        
        // Response is a JSON object with encryptedData field
        assertThat(encryptedResponse).contains("encryptedData");
        assertThat(encryptedResponse).contains("algorithm");
    }
    
    /**
     * Test 7: Test combined async endpoint (multiple CompletableFutures)
     */
    @Test
    public void testCombinedAsyncEndpoint() throws Exception {
        // When
        MvcResult result = mockMvc.perform(get("/api/v1/data/combined/999"))
            .andExpect(status().isOk())
            .andExpect(header().string("X-Encrypted", "true"))
            .andReturn();
        
        // Then
        String encryptedBody = result.getResponse().getContentAsString();
        String decryptedBody = encryptionService.decrypt(encryptedBody);
        
        assertThat(decryptedBody).contains("data");
        assertThat(decryptedBody).contains("metadata");
        assertThat(decryptedBody).contains("999");
    }
    
    /**
     * Test 8: Test error handling with CompletableFuture
     */
    @Test
    public void testErrorHandlingInAsyncEndpoint() throws Exception {
        // When - invalid ID might trigger error path
        MvcResult result = mockMvc.perform(get("/api/v1/data/invalid"))
            .andExpect(status().isOk()) // Still OK, might be encrypted error
            .andReturn();
        
        // Then
        String encryptedBody = result.getResponse().getContentAsString();
        String decryptedBody = encryptionService.decrypt(encryptedBody);
        
        // Should contain either valid data or error message
        assertThat(decryptedBody).isNotEmpty();
    }
}

/**
 * Unit tests for EncryptionService
 */
public class EncryptionServiceTest {
    
    private EncryptionService encryptionService;
    
    public void setUp() {
        encryptionService = new EncryptionService();
    }
    
    /**
     * Test encryption/decryption with various data types
     */
    @Test
    public void testEncryptionWithDifferentDataTypes() {
        // String
        testRoundTrip("Simple string");
        
        // JSON
        testRoundTrip("{\"key\": \"value\", \"number\": 42}");
        
        // Long text
        testRoundTrip("Lorem ipsum dolor sit amet, consectetur adipiscing elit. ".repeat(100));
        
        // Special characters
        testRoundTrip("Special chars: !@#$%^&*()_+-=[]{}|;':\",./<>?");
        
        // Unicode
        testRoundTrip("Unicode: こんにちは 世界 🌍");
    }
    
    private void testRoundTrip(String data) {
        String encrypted = encryptionService.encrypt(data);
        String decrypted = encryptionService.decrypt(encrypted);
        assertThat(decrypted).isEqualTo(data);
    }
    
    /**
     * Test that invalid encrypted data fails decryption
     */
    @Test
    public void testDecryptionWithTamperedData() {
        // Given
        String plaintext = "Important Data";
        String encrypted = encryptionService.encrypt(plaintext);
        
        // When - tamper with encrypted data
        String tampered = encrypted.substring(0, encrypted.length() - 10) + "corrupted!";
        
        // Then - should throw exception
        org.junit.jupiter.api.Assertions.assertThrows(
            RuntimeException.class,
            () -> encryptionService.decrypt(tampered)
        );
    }
}

/**
 * Tests for CompletableFuture completion and response handling
 */
public class CompletableFutureFlowTest {
    
    private DataService dataService;
    
    public void setUp() {
        dataService = new DataService();
    }
    
    /**
     * Test that CompletableFuture properly completes
     */
    @Test
    public void testCompletableFutureCompletion() throws Exception {
        // Given
        String id = "test-id";
        
        // When
        java.util.concurrent.CompletableFuture<String> future = dataService.fetchDataAsync(id);
        String result = future.get(); // Wait for completion
        
        // Then
        assertThat(result).contains("Data for ID: test-id");
    }
    
    /**
     * Test that async operations don't block thread
     */
    @Test
    public void testAsyncNonBlocking() throws Exception {
        // Given
        long startTime = System.currentTimeMillis();
        
        // When - start multiple async operations
        java.util.concurrent.CompletableFuture<String> future1 = dataService.fetchDataAsync("1");
        java.util.concurrent.CompletableFuture<String> future2 = dataService.fetchDataAsync("2");
        java.util.concurrent.CompletableFuture<String> future3 = dataService.fetchDataAsync("3");
        
        long timeBetweenStarts = System.currentTimeMillis() - startTime;
        
        // Then - all futures started very quickly (non-blocking)
        assertThat(timeBetweenStarts).isLessThan(100); // Should be < 100ms
        
        // And they complete when ready
        String result1 = future1.get();
        String result2 = future2.get();
        String result3 = future3.get();
        
        assertThat(result1).contains("Data for ID: 1");
        assertThat(result2).contains("Data for ID: 2");
        assertThat(result3).contains("Data for ID: 3");
    }
}
