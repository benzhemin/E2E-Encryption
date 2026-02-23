package com.example.crypto.service;

import com.example.crypto.exception.CryptoException;
import com.example.crypto.util.JwkUtil;
import org.springframework.stereotype.Service;

import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.Map;
import java.util.UUID;

@Service
public class PhotoUploadService {

    private final SessionKeyStore sessionKeyStore;
    private final KeyExchangeService keyExchangeService;
    private final PhotoEncryptionService photoEncryptionService;

    public PhotoUploadService(SessionKeyStore sessionKeyStore,
                              KeyExchangeService keyExchangeService,
                              PhotoEncryptionService photoEncryptionService) {
        this.sessionKeyStore = sessionKeyStore;
        this.keyExchangeService = keyExchangeService;
        this.photoEncryptionService = photoEncryptionService;
    }

    public String processUpload(String sessionId, Map<String, ?> clientPublicKeyJwk,
                                byte[] iv, byte[] encryptedPhoto) {
        // Retrieve and consume the server key pair (single-use)
        KeyPair serverKeyPair = sessionKeyStore.getAndRemove(sessionId)
                .orElseThrow(() -> new CryptoException(
                        "Session not found or expired: " + sessionId));

        // Reconstruct the client's public key from JWK
        ECPublicKey clientPublicKey = JwkUtil.jwkToEcPublicKey(clientPublicKeyJwk);

        // Derive the same shared AES key via ECDH + HKDF
        byte[] derivedKey = keyExchangeService.deriveSharedKey(
                serverKeyPair.getPrivate(), clientPublicKey, sessionId);

        // Decrypt the client-encrypted photo
        byte[] plainPhoto = keyExchangeService.decryptClientPhoto(derivedKey, iv, encryptedPhoto);

        // Re-encrypt with the master key for at-rest storage
        byte[] storedEncrypted = photoEncryptionService.encrypt(plainPhoto);

        // In a real system, persist storedEncrypted to object storage here
        String photoId = UUID.randomUUID().toString();
        return photoId;
    }
}
