package com.example.crypto.dto;

import java.time.Instant;

public record ErrorResponse(String error, String message, Instant timestamp) {}
