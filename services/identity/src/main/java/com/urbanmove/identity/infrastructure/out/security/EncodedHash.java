package com.urbanmove.identity.infrastructure.out.security;

import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import java.util.Base64;
import java.util.Optional;

/** Hash guardado como {@code pbkdf2_sha512$<iteraciones>$<sal>$<clave>}, con la sal y la clave en Base64. */
record EncodedHash(int iterations, byte[] salt, byte[] key) {

    private static final String PREFIX = "pbkdf2_sha512";

    EncodedHash {
        if (salt.length == 0 || key.length == 0) {
            throw new IllegalArgumentException("salt and key must not be empty");
        }
    }

    /** Vacío si el texto no sigue el formato. */
    static Optional<EncodedHash> parse(PasswordHash hash) {
        String[] parts = hash.value().split("\\$", -1);
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            Base64.Decoder base64 = Base64.getDecoder();
            return Optional.of(new EncodedHash(
                    Integer.parseInt(parts[1]), base64.decode(parts[2]), base64.decode(parts[3])));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    PasswordHash encode() {
        Base64.Encoder base64 = Base64.getEncoder();
        return new PasswordHash(String.join(
                "$", PREFIX, Integer.toString(iterations), base64.encodeToString(salt), base64.encodeToString(key)));
    }
}
