package com.example.crypto.service;

import com.example.crypto.config.CryptoProperties;
import com.example.crypto.exception.CryptoException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhotoEncryptionServiceTest {

    private PhotoEncryptionService service;

    @BeforeEach
    void setUp() {
        service = createServiceWithKey(generateRandomKey());
    }

    @Test
    void encryptAndDecrypt_roundtrip_returnsOriginalData() {
        byte[] original = "fake-photo-data-jpeg-header-bytes".getBytes();

        byte[] encrypted = service.encrypt(original);
        byte[] decrypted = service.decrypt(encrypted);

        assertThat(decrypted).isEqualTo(original);
    }

    @Test
    void encrypt_producesCorrectFormat() {
        byte[] original = "test".getBytes();

        byte[] encrypted = service.encrypt(original);

        // version(1) + IV(12) + ciphertext(4) + GCM tag(16) = 33
        assertThat(encrypted.length).isEqualTo(1 + 12 + original.length + 16);
        assertThat(encrypted[0]).isEqualTo((byte) 1); // version
    }

    @Test
    void encrypt_producesDifferentCiphertextEachTime() {
        byte[] original = "same-input".getBytes();

        byte[] encrypted1 = service.encrypt(original);
        byte[] encrypted2 = service.encrypt(original);

        // Different IVs mean different ciphertext
        assertThat(encrypted1).isNotEqualTo(encrypted2);

        // But both decrypt to the same plaintext
        assertThat(service.decrypt(encrypted1)).isEqualTo(original);
        assertThat(service.decrypt(encrypted2)).isEqualTo(original);
    }

    @Test
    void decrypt_detectsTamperedCiphertext() {
        byte[] original = "sensitive-photo".getBytes();
        byte[] encrypted = service.encrypt(original);

        // Flip a bit in the ciphertext area (after the 13-byte header)
        encrypted[15] ^= 0x01;

        assertThatThrownBy(() -> service.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Decryption failed");
    }

    @Test
    void decrypt_failsWithWrongKey() {
        byte[] original = "secret-photo".getBytes();
        byte[] encrypted = service.encrypt(original);

        PhotoEncryptionService otherService = createServiceWithKey(generateRandomKey());

        assertThatThrownBy(() -> otherService.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Decryption failed");
    }

    @Test
    void encryptAndDecrypt_emptyInput() {
        byte[] original = new byte[0];

        byte[] encrypted = service.encrypt(original);
        byte[] decrypted = service.decrypt(encrypted);

        assertThat(decrypted).isEqualTo(original);
    }

    @Test
    void decrypt_rejectsTooShortData() {
        byte[] tooShort = new byte[5];

        assertThatThrownBy(() -> service.decrypt(tooShort))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("too short");
    }

    @Test
    void decrypt_rejectsWrongVersion() {
        byte[] encrypted = service.encrypt("test".getBytes());
        encrypted[0] = 99; // unsupported version

        assertThatThrownBy(() -> service.decrypt(encrypted))
                .isInstanceOf(CryptoException.class)
                .hasMessageContaining("Unsupported format version");
    }

    @Test
    void encryptFileAndDecryptFile_roundtrip(@TempDir Path tempDir) throws Exception {
        byte[] original = "photo-file-contents-with-binary-data".getBytes();
        Path inputFile = tempDir.resolve("photo.jpg");
        Path encryptedFile = tempDir.resolve("photo.enc");
        Path decryptedFile = tempDir.resolve("photo-decrypted.jpg");

        Files.write(inputFile, original);

        service.encryptFile(inputFile, encryptedFile);
        service.decryptFile(encryptedFile, decryptedFile);

        assertThat(Files.readAllBytes(decryptedFile)).isEqualTo(original);
    }

    private static PhotoEncryptionService createServiceWithKey(byte[] key) {
        CryptoProperties properties = new CryptoProperties();
        properties.setMasterKey(Base64.getEncoder().encodeToString(key));
        return new PhotoEncryptionService(properties);
    }

    private static byte[] generateRandomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }
}
