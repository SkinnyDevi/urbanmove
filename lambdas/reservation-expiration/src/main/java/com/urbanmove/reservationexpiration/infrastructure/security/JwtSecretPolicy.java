package com.urbanmove.reservationexpiration.infrastructure.security;

import java.nio.charset.StandardCharsets;

/** Política compartida de validación para el secreto HS256 de los JWT. */
public final class JwtSecretPolicy {

    public static final int MIN_SECRET_LENGTH = 32;

    private JwtSecretPolicy() {
    }

    public static byte[] validate(String secret) {
        if (secret == null) {
            throw new IllegalArgumentException(
                    "JWT_SECRET must be at least " + MIN_SECRET_LENGTH
                            + " characters and " + MIN_SECRET_LENGTH + " UTF-8 bytes");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.length() < MIN_SECRET_LENGTH || bytes.length < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException(
                    "JWT_SECRET must be at least " + MIN_SECRET_LENGTH
                            + " characters and " + MIN_SECRET_LENGTH + " UTF-8 bytes");
        }
        return bytes;
    }
}
