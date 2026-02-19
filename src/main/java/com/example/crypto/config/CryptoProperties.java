package com.example.crypto.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Base64;

@ConfigurationProperties(prefix = "crypto")
public class CryptoProperties {

    private String masterKey;

    public String getMasterKey() {
        return masterKey;
    }

    public void setMasterKey(String masterKey) {
        this.masterKey = masterKey;
    }

    public byte[] getDecodedMasterKey() {
        return Base64.getDecoder().decode(masterKey);
    }

    @PostConstruct
    void validate() {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalStateException("crypto.master-key must be configured");
        }
        byte[] decoded = Base64.getDecoder().decode(masterKey);
        if (decoded.length != 32) {
            throw new IllegalStateException(
                    "crypto.master-key must be exactly 32 bytes (256-bit) after base64 decode, got " + decoded.length);
        }
    }
}
