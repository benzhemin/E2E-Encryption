package com.example.encryption;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Service;

/**
 * Service that handles AES encryption and decryption of data.
 * Used by both controllers and response filters to protect data.
 */
@Service
public class EncryptionService {
    
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int GCM_NONCE_LENGTH = 12; // 96 bits
    private static final int GCM_TAG_LENGTH = 128;  // 128 bits
    private static final int AES_KEY_SIZE = 256;
    
    private SecretKey secretKey;
    
    public EncryptionService() {
        // Initialize with a secret key (in production, load from KeyStore)
        this.secretKey = generateSecretKey();
    }
    
    /**
     * Generates a new AES secret key.
     */
    private SecretKey generateSecretKey() {
        try {
            KeyGenerator keyGenerator = KeyGenerator.getInstance("AES");
            keyGenerator.init(AES_KEY_SIZE, new SecureRandom());
            return keyGenerator.generateKey();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate secret key", e);
        }
    }
    
    /**
     * Encrypts plain text using AES-256-GCM.
     * Returns Base64 encoded: [nonce(12 bytes) + ciphertext + tag]
     */
    public String encrypt(String plainText) {
        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            
            // Generate random nonce (IV)
            byte[] nonce = new byte[GCM_NONCE_LENGTH];
            new SecureRandom().nextBytes(nonce);
            
            // Initialize cipher with GCM parameters
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, nonce);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, spec);
            
            // Encrypt the data
            byte[] plainBytes = plainText.getBytes(StandardCharsets.UTF_8);
            byte[] encryptedBytes = cipher.doFinal(plainBytes);
            
            // Combine nonce + ciphertext + tag
            ByteBuffer buffer = ByteBuffer.allocate(nonce.length + encryptedBytes.length);
            buffer.put(nonce);
            buffer.put(encryptedBytes);
            
            // Return Base64 encoded result
            return Base64.getEncoder().encodeToString(buffer.array());
        } catch (Exception e) {
            throw new RuntimeException("Encryption failed", e);
        }
    }
    
    /**
     * Decrypts Base64 encoded ciphertext using AES-256-GCM.
     * Extracts nonce and ciphertext, then decrypts.
     */
    public String decrypt(String encryptedData) {
        try {
            // Decode Base64
            byte[] decodedData = Base64.getDecoder().decode(encryptedData);
            
            ByteBuffer buffer = ByteBuffer.wrap(decodedData);
            
            // Extract nonce
            byte[] nonce = new byte[GCM_NONCE_LENGTH];
            buffer.get(nonce);
            
            // Extract ciphertext + tag
            byte[] cipherText = new byte[buffer.remaining()];
            buffer.get(cipherText);
            
            // Initialize cipher for decryption
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, nonce);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec);
            
            // Decrypt
            byte[] plainBytes = cipher.doFinal(cipherText);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("Decryption failed", e);
        }
    }
    
    /**
     * Encrypts an object serialized to JSON.
     */
    public String encryptObject(String jsonString) {
        return encrypt(jsonString);
    }
    
    /**
     * Decrypts and returns a JSON string that can be deserialized.
     */
    public String decryptObject(String encryptedJson) {
        return decrypt(encryptedJson);
    }
}
