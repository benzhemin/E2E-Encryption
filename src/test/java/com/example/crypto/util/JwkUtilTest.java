package com.example.crypto.util;

import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class JwkUtilTest {

    @Test
    void ecPublicKeyToJwk_roundtrip() throws Exception {
        KeyPair kp = generateP256KeyPair();
        ECPublicKey original = (ECPublicKey) kp.getPublic();

        Map<String, String> jwk = JwkUtil.ecPublicKeyToJwk(original);
        ECPublicKey restored = JwkUtil.jwkToEcPublicKey(jwk);

        assertThat(restored.getW().getAffineX()).isEqualTo(original.getW().getAffineX());
        assertThat(restored.getW().getAffineY()).isEqualTo(original.getW().getAffineY());
    }

    @Test
    void jwkContainsExpectedFields() throws Exception {
        KeyPair kp = generateP256KeyPair();
        Map<String, String> jwk = JwkUtil.ecPublicKeyToJwk((ECPublicKey) kp.getPublic());

        assertThat(jwk).containsKeys("kty", "crv", "x", "y");
        assertThat(jwk.get("kty")).isEqualTo("EC");
        assertThat(jwk.get("crv")).isEqualTo("P-256");
    }

    @Test
    void multipleKeysProduceDifferentJwks() throws Exception {
        Map<String, String> jwk1 = JwkUtil.ecPublicKeyToJwk((ECPublicKey) generateP256KeyPair().getPublic());
        Map<String, String> jwk2 = JwkUtil.ecPublicKeyToJwk((ECPublicKey) generateP256KeyPair().getPublic());

        assertThat(jwk1.get("x")).isNotEqualTo(jwk2.get("x"));
    }

    private static KeyPair generateP256KeyPair() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }
}
