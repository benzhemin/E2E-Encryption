package com.example.crypto.dto;

import java.util.Map;

public record KeyExchangeResponse(String sessionId, Map<String, String> serverPublicKey) {}
