package com.urbanmove.incidents.architecture.usecases;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** Petición con clave de idempotencia y huella de su operación y contenido. */
public record IdempotentRequest(UUID key, String fingerprint) {

    /** Cada campo va precedido de su longitud, para que dos listas distintas nunca den el mismo texto. */
    public static IdempotentRequest of(UUID key, String operation, String... fields) {
        StringBuilder canonical = new StringBuilder();
        append(canonical, operation);
        for (String field : fields) {
            append(canonical, field);
        }
        return new IdempotentRequest(key, sha256(canonical.toString()));
    }

    public IdempotencyRecord recordFor(IncidentId incidentId) {
        return new IdempotencyRecord(key, fingerprint, incidentId);
    }

    private static void append(StringBuilder canonical, String field) {
        canonical.append(field.length()).append(':').append(field);
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", impossible);
        }
    }
}
