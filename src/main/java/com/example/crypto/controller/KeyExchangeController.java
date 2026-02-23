package com.example.crypto.controller;

import com.example.crypto.dto.KeyExchangeResponse;
import com.example.crypto.service.KeyExchangeService;
import com.example.crypto.service.SessionKeyStore;
import com.example.crypto.util.JwkUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.util.Map;

@RestController
@RequestMapping("/api/crypto")
public class KeyExchangeController {

    private final KeyExchangeService keyExchangeService;
    private final SessionKeyStore sessionKeyStore;

    public KeyExchangeController(KeyExchangeService keyExchangeService,
                                 SessionKeyStore sessionKeyStore) {
        this.keyExchangeService = keyExchangeService;
        this.sessionKeyStore = sessionKeyStore;
    }

    @PostMapping("/sessions")
    public ResponseEntity<KeyExchangeResponse> createSession() {
        KeyPair keyPair = keyExchangeService.generateEcKeyPair();
        String sessionId = sessionKeyStore.store(keyPair);
        Map<String, String> jwk = JwkUtil.ecPublicKeyToJwk((ECPublicKey) keyPair.getPublic());

        return ResponseEntity.ok(new KeyExchangeResponse(sessionId, jwk));
    }
}
