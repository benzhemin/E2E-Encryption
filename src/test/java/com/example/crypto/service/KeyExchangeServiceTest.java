package com.example.crypto.service;

import com.example.crypto.exception.CryptoException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.KeyPair;
import java.security.SecureRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeyExchangeServiceTest {

    private KeyExchangeService service;

    @BeforeEach
    void setUp() {
        service = new KeyExchangeService();
    }

    @Test
    void bothSidesDeriveTheSameKey() {
        KeyPair serverKp = service.generateEcKeyPair();
        KeyPair clientKp = service.generateEcKeyPair();
        String sessionId = "test-session-123";

        byte[] serverDerived = service.deriveSharedKey(
                serverKp.getPrivate(), clientKp.getPublic(), sessionId);
        byte[] clientDerived = service.deriveSharedKey(
                clientKp.getPrivate(), serverKp.getPublic(), sessionId);

        assertThat(serverDerived).isEqualTo(clientDerived);
        assertThat(serverDerived).hasSize(32); // AES-256
    }

    @Test
    void differentSessionIdsProduceDifferentKeys() {
        KeyPair serverKp = service.generateEcKeyPair();
        KeyPair clientKp = service.generateEcKeyPair();

        byte[] key1 = service.deriveSharedKey(
                serverKp.getPrivate(), clientKp.getPublic(), "session-A");
        byte[] key2 = service.deriveSharedKey(
                serverKp.getPrivate(), clientKp.getPublic(), "session-B");

        assertThat(key1).isNotEqualTo(key2);
    }

    @Test
    void encryptAndDecryptRoundtrip() throws Exception {
        KeyPair serverKp = service.generateEcKeyPair();
        KeyPair clientKp = service.generateEcKeyPair();
        String sessionId = "roundtrip-session";

        byte[] derivedKey = service.deriveSharedKey(
                clientKp.getPrivate(), serverKp.getPublic(), sessionId);

        // Client encrypts
        byte[] plaintext = "photo-data-here".getBytes();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derivedKey, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal(plaintext);

        // Server decrypts with independently derived key
        byte[] serverKey = service.deriveSharedKey(
                serverKp.getPrivate(), clientKp.getPublic(), sessionId);
        byte[] decrypted = service.decryptClientPhoto(serverKey, iv, ciphertext);

        assertThat(decrypted).isEqualTo(plaintext);
    }

    @Test
    void decryptDetectsTampering() throws Exception {
        KeyPair serverKp = service.generateEcKeyPair();
        KeyPair clientKp = service.generateEcKeyPair();
        String sessionId = "tamper-session";

        byte[] derivedKey = service.deriveSharedKey(
                clientKp.getPrivate(), serverKp.getPublic(), sessionId);

        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derivedKey, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] ciphertext = cipher.doFinal("original".getBytes());

        // Tamper
        ciphertext[0] ^= 0x01;

        byte[] serverKey = service.deriveSharedKey(
                serverKp.getPrivate(), clientKp.getPublic(), sessionId);

        assertThatThrownBy(() -> service.decryptClientPhoto(serverKey, iv, ciphertext))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("tampered");
    }

    @Test
    void decryptRejectsInvalidIvLength() {
        byte[] key = new byte[32];
        byte[] badIv = new byte[8]; // wrong length
        byte[] ciphertext = new byte[32];

        assertThatThrownBy(() -> service.decryptClientPhoto(key, badIv, ciphertext))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("IV must be 12 bytes");
    }
}
