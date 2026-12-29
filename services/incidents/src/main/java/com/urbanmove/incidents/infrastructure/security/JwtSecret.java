package com.urbanmove.incidents.infrastructure.security;

import java.nio.charset.StandardCharsets;

/** Secreto HS256 que comparten los servicios para firmar y verificar los JWT. */
public record JwtSecret(String value) {

    private static final int MIN_LENGTH = 32;

    /** 32 caracteres ocupan siempre al menos 32 bytes en UTF-8. */
    public JwtSecret {
        if (value == null || value.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("JWT_SECRET must have at least 32 characters and 32 UTF-8 bytes");
        }
    }

    public byte[] bytes() {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return "JwtSecret[REDACTED]";
    }
}
