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

@Service
public class PhotoEncryptionService {

    private static final byte FORMAT_VERSION = 1;
    private static final int IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int HEADER_SIZE = 1 + IV_LENGTH; // version + IV

    private final SecretKeySpec secretKey;
    private final SecureRandom secureRandom;

    public PhotoEncryptionService(CryptoProperties properties) {
        this.secretKey = new SecretKeySpec(properties.getDecodedMasterKey(), "AES");
        this.secureRandom = new SecureRandom();
    }

    public byte[] encrypt(byte[] plainPhoto) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plainPhoto);

            // [1-byte version][12-byte IV][ciphertext + 16-byte GCM auth tag]
            ByteBuffer buffer = ByteBuffer.allocate(HEADER_SIZE + ciphertext.length);
            buffer.put(FORMAT_VERSION);
            buffer.put(iv);
            buffer.put(ciphertext);
            return buffer.array();
        } catch (Exception e) {
            throw new CryptoException("Encryption failed", e);
        }
    }

    public byte[] decrypt(byte[] encryptedData) {
        if (encryptedData.length < HEADER_SIZE) {
            throw new CryptoException("Encrypted data too short to contain header");
        }

        ByteBuffer buffer = ByteBuffer.wrap(encryptedData);

        byte version = buffer.get();
        if (version != FORMAT_VERSION) {
            throw new CryptoException("Unsupported format version: " + version);
        }

        byte[] iv = new byte[IV_LENGTH];
        buffer.get(iv);

        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);

        try {
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(ciphertext);
        } catch (Exception e) {
            throw new CryptoException("Decryption failed — data may be tampered or key mismatch", e);
        }
    }

    public void encryptFile(Path input, Path output) {
        try {
            byte[] plainData = Files.readAllBytes(input);
            byte[] encrypted = encrypt(plainData);
            Files.write(output, encrypted);
        } catch (IOException e) {
            throw new CryptoException("Failed to encrypt file: " + input, e);
        }
    }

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
