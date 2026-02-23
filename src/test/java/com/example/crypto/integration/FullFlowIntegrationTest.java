package com.example.crypto.integration;

import com.example.crypto.dto.KeyExchangeResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class FullFlowIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void fullEcdhEncryptUploadFlow() throws Exception {
        // Step 1: Create session — get server public key
        MvcResult sessionResult = mockMvc.perform(post("/api/crypto/sessions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").isNotEmpty())
                .andExpect(jsonPath("$.serverPublicKey.kty").value("EC"))
                .andReturn();

        KeyExchangeResponse sessionResponse = objectMapper.readValue(
                sessionResult.getResponse().getContentAsString(), KeyExchangeResponse.class);

        String sessionId = sessionResponse.sessionId();
        Map<String, String> serverJwk = sessionResponse.serverPublicKey();

        // Step 2: Client generates key pair
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair clientKp = kpg.generateKeyPair();

        // Step 3: Reconstruct server public key from JWK
        ECPublicKey serverPubKey = jwkToEcPublicKey(serverJwk);

        // Step 4: Client derives shared key via ECDH + HKDF
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(clientKp.getPrivate());
        ka.doPhase(serverPubKey, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] salt = sessionId.getBytes(StandardCharsets.UTF_8);
        byte[] info = "photo-enc-v1".getBytes(StandardCharsets.UTF_8);
        byte[] derivedKey = hkdfSha256(sharedSecret, salt, info, 32);

        // Step 5: Client encrypts photo
        byte[] photoData = "fake-jpeg-photo-binary-data-here".getBytes();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derivedKey, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal(photoData);

        // Step 6: Build client public key JWK
        ECPublicKey clientPub = (ECPublicKey) clientKp.getPublic();
        String clientJwkJson = objectMapper.writeValueAsString(Map.of(
                "kty", "EC",
                "crv", "P-256",
                "x", Base64.getUrlEncoder().withoutPadding().encodeToString(
                        toFixedLength(clientPub.getW().getAffineX(), 32)),
                "y", Base64.getUrlEncoder().withoutPadding().encodeToString(
                        toFixedLength(clientPub.getW().getAffineY(), 32))
        ));

        // Step 7: Upload encrypted photo
        MockMultipartFile encryptedFile = new MockMultipartFile(
                "encryptedPhoto", "photo.enc", "application/octet-stream", ciphertext);

        mockMvc.perform(multipart("/api/photos")
                        .file(encryptedFile)
                        .param("sessionId", sessionId)
                        .param("clientPublicKey", clientJwkJson)
                        .param("iv", Base64.getEncoder().encodeToString(iv)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.photoId").isNotEmpty())
                .andExpect(jsonPath("$.status").value("encrypted"));
    }

    @Test
    void replaySessionFails() throws Exception {
        // Create session
        MvcResult sessionResult = mockMvc.perform(post("/api/crypto/sessions"))
                .andExpect(status().isOk())
                .andReturn();

        KeyExchangeResponse sessionResponse = objectMapper.readValue(
                sessionResult.getResponse().getContentAsString(), KeyExchangeResponse.class);
        String sessionId = sessionResponse.sessionId();
        Map<String, String> serverJwk = sessionResponse.serverPublicKey();

        // First upload succeeds
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair clientKp = kpg.generateKeyPair();

        ECPublicKey serverPubKey = jwkToEcPublicKey(serverJwk);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(clientKp.getPrivate());
        ka.doPhase(serverPubKey, true);
        byte[] sharedSecret = ka.generateSecret();
        byte[] derivedKey = hkdfSha256(sharedSecret,
                sessionId.getBytes(StandardCharsets.UTF_8),
                "photo-enc-v1".getBytes(StandardCharsets.UTF_8), 32);

        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derivedKey, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal("photo".getBytes());

        ECPublicKey clientPub = (ECPublicKey) clientKp.getPublic();
        String clientJwkJson = objectMapper.writeValueAsString(Map.of(
                "kty", "EC", "crv", "P-256",
                "x", Base64.getUrlEncoder().withoutPadding().encodeToString(
                        toFixedLength(clientPub.getW().getAffineX(), 32)),
                "y", Base64.getUrlEncoder().withoutPadding().encodeToString(
                        toFixedLength(clientPub.getW().getAffineY(), 32))
        ));

        MockMultipartFile encryptedFile = new MockMultipartFile(
                "encryptedPhoto", "photo.enc", "application/octet-stream", ciphertext);

        // First upload — succeeds
        mockMvc.perform(multipart("/api/photos")
                        .file(encryptedFile)
                        .param("sessionId", sessionId)
                        .param("clientPublicKey", clientJwkJson)
                        .param("iv", Base64.getEncoder().encodeToString(iv)))
                .andExpect(status().isOk());

        // Replay — fails (session consumed)
        mockMvc.perform(multipart("/api/photos")
                        .file(encryptedFile)
                        .param("sessionId", sessionId)
                        .param("clientPublicKey", clientJwkJson)
                        .param("iv", Base64.getEncoder().encodeToString(iv)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
    }

    // --- Helpers (duplicate HKDF + JWK logic to simulate browser-side) ---

    private static ECPublicKey jwkToEcPublicKey(Map<String, String> jwk) throws Exception {
        byte[] x = Base64.getUrlDecoder().decode(jwk.get("x"));
        byte[] y = Base64.getUrlDecoder().decode(jwk.get("y"));
        ECPoint point = new ECPoint(new BigInteger(1, x), new BigInteger(1, y));
        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
        KeyFactory kf = KeyFactory.getInstance("EC");
        return (ECPublicKey) kf.generatePublic(new ECPublicKeySpec(point, ecSpec));
    }

    private static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) throws Exception {
        Mac extractMac = Mac.getInstance("HmacSHA256");
        extractMac.init(new SecretKeySpec(salt.length > 0 ? salt : new byte[32], "HmacSHA256"));
        byte[] prk = extractMac.doFinal(ikm);

        Mac expandMac = Mac.getInstance("HmacSHA256");
        expandMac.init(new SecretKeySpec(prk, "HmacSHA256"));
        int hashLen = 32;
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
    }

    private static byte[] toFixedLength(BigInteger value, int length) {
        byte[] bytes = value.toByteArray();
        if (bytes.length == length) return bytes;
        byte[] result = new byte[length];
        if (bytes.length > length) {
            System.arraycopy(bytes, bytes.length - length, result, 0, length);
        } else {
            System.arraycopy(bytes, 0, result, length - bytes.length, bytes.length);
        }
        return result;
    }
}
