package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/** Seudonimiza email y fullName de UserRegistered con SHA-256 sin mutar el evento raw/. */
public final class Sha256UserRegisteredPseudonymizer implements PiiPseudonymizer {
    private static final String USER_REGISTERED = "UserRegistered";

    @Override
    public PseudonymizationResult pseudonymize(EventEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        ObjectNode copy = envelope.payload().deepCopy();
        if (!USER_REGISTERED.equals(envelope.eventType())) {
            return new PseudonymizationResult(copy, false);
        }

        String normalizedEmail = requiredText(copy, "email").trim().toLowerCase(Locale.ROOT);
        String normalizedName = requiredText(copy, "fullName").trim();

        copy.remove("email");
        copy.remove("fullName");
        copy.put("emailHash", sha256Hex(normalizedEmail));
        copy.put("fullNameHash", sha256Hex(normalizedName));
        return new PseudonymizationResult(copy, true);
    }

    public static String sha256Hex(String value) {
        Objects.requireNonNull(value, "value");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static String requiredText(ObjectNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("UserRegistered payload missing text field: " + field);
        }
        return node.asText();
    }
}
