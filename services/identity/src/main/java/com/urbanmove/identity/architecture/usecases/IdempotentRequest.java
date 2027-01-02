package com.urbanmove.identity.architecture.usecases;

import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Petición con clave de idempotencia, operación y huella de su contenido. */
public record IdempotentRequest(UUID key, String operation, String fingerprint) {

    /**
     * La huella es la que se guarda en DynamoDB: SHA-256 de los campos como `longitud:valor`, separados por `|`.
     *
     * <p>La contraseña no debe formar parte de los campos.
     */
    public static IdempotentRequest of(UUID key, String operation, String... fields) {
        String canonical = Stream.of(fields)
                .map(field -> field.length() + ":" + field)
                .collect(Collectors.joining("|"));
        return new IdempotentRequest(key, operation, sha256(canonical));
    }

    public IdempotencyStore.IdempotencyRecord recordFor(UserId userId) {
        return new IdempotencyStore.IdempotencyRecord(operation, fingerprint, userId);
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
