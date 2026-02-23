package com.example.crypto.service;

import com.example.crypto.exception.CryptoException;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

@Service
public class KeyExchangeService {

    private static final String EC_ALGORITHM = "EC";
    private static final String ECDH_ALGORITHM = "ECDH";
    private static final String CURVE = "secp256r1";
    private static final String HKDF_INFO = "photo-enc-v1";
    private static final int AES_KEY_LENGTH = 32;
    private static final int GCM_TAG_BITS = 128;
    private static final int GCM_IV_LENGTH = 12;

    public KeyPair generateEcKeyPair() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance(EC_ALGORITHM);
            kpg.initialize(new ECGenParameterSpec(CURVE));
            return kpg.generateKeyPair();
        } catch (Exception e) {
            throw new CryptoException("Failed to generate EC key pair", e);
        }
    }

    public byte[] deriveSharedKey(PrivateKey privateKey, PublicKey publicKey, String sessionId) {
        try {
            KeyAgreement ka = KeyAgreement.getInstance(ECDH_ALGORITHM);
            ka.init(privateKey);
            ka.doPhase(publicKey, true);
            byte[] sharedSecret = ka.generateSecret();

            byte[] salt = sessionId.getBytes(StandardCharsets.UTF_8);
            byte[] info = HKDF_INFO.getBytes(StandardCharsets.UTF_8);
            return hkdfSha256(sharedSecret, salt, info, AES_KEY_LENGTH);
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("ECDH key derivation failed", e);
        }
    }

    public byte[] decryptClientPhoto(byte[] derivedKey, byte[] iv, byte[] ciphertext) {
        try {
            if (iv.length != GCM_IV_LENGTH) {
                throw new CryptoException("IV must be " + GCM_IV_LENGTH + " bytes, got " + iv.length);
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(derivedKey, "AES");
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(ciphertext);
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("AES-GCM decryption failed — data may be tampered", e);
        }
    }

    /**
     * RFC 5869 HKDF using HmacSHA256.
     * Step 1: Extract — PRK = HMAC(salt, IKM)
     * Step 2: Expand — OKM = T(1) || T(2) || ... truncated to length
     */
    private byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) {
        try {
            // Extract
            Mac extractMac = Mac.getInstance("HmacSHA256");
            extractMac.init(new SecretKeySpec(salt.length > 0 ? salt : new byte[32], "HmacSHA256"));
            byte[] prk = extractMac.doFinal(ikm);

            // Expand
            Mac expandMac = Mac.getInstance("HmacSHA256");
            expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));

            int hashLen = 32; // SHA-256 output
            int n = (int) Math.ceil((double) length / hashLen);
            byte[] okm = new byte[n * hashLen];
            byte[] t = new byte[0];

            for (int i = 1; i <= n; i++) {
                expandMac.reset();
                expandMac.update(t);
                expandMac.update(info);
                expandMac.update((byte) i);
                t = expandMac.doFinal();
                System.arraycopy(t, 0, okm, (i - 1) * hashLen, hashLen);
            }

            return Arrays.copyOf(okm, length);
        } catch (Exception e) {
            throw new CryptoException("HKDF-SHA256 failed", e);
        }
    }
}
