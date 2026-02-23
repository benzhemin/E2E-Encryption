package com.example.crypto.util;

import com.example.crypto.exception.CryptoException;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

public final class JwkUtil {

    private static final Base64.Encoder B64URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DEC = Base64.getUrlDecoder();
    private static final int P256_COORD_BYTES = 32;

    private JwkUtil() {}

    public static Map<String, String> ecPublicKeyToJwk(ECPublicKey key) {
        ECPoint point = key.getW();
        byte[] x = toFixedLength(point.getAffineX(), P256_COORD_BYTES);
        byte[] y = toFixedLength(point.getAffineY(), P256_COORD_BYTES);

        Map<String, String> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("crv", "P-256");
        jwk.put("x", B64URL_ENC.encodeToString(x));
        jwk.put("y", B64URL_ENC.encodeToString(y));
        return jwk;
    }

    public static ECPublicKey jwkToEcPublicKey(Map<String, ?> jwk) {
        try {
            String crv = (String) jwk.get("crv");
            if (!"P-256".equals(crv)) {
                throw new CryptoException("Unsupported curve: " + crv);
            }

            byte[] x = B64URL_DEC.decode((String) jwk.get("x"));
            byte[] y = B64URL_DEC.decode((String) jwk.get("y"));

            ECPoint point = new ECPoint(new BigInteger(1, x), new BigInteger(1, y));

            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);

            KeyFactory kf = KeyFactory.getInstance("EC");
            return (ECPublicKey) kf.generatePublic(new ECPublicKeySpec(point, ecSpec));
        } catch (CryptoException e) {
            throw e;
        } catch (Exception e) {
            throw new CryptoException("Failed to parse JWK to ECPublicKey", e);
        }
    }

    private static byte[] toFixedLength(BigInteger value, int length) {
        byte[] bytes = value.toByteArray();
        if (bytes.length == length) {
            return bytes;
        }
        byte[] result = new byte[length];
        if (bytes.length > length) {
            // Strip leading zero byte (sign bit)
            System.arraycopy(bytes, bytes.length - length, result, 0, length);
        } else {
            // Pad with leading zeros
            System.arraycopy(bytes, 0, result, length - bytes.length, bytes.length);
        }
        return result;
    }
}
