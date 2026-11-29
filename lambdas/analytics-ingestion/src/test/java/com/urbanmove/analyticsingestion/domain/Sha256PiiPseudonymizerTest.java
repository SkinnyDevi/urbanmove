package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Seudonimización SHA-256 de PII en UserRegistered (docs/datamarts/README.md 2.2). */
class Sha256PiiPseudonymizerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PiiPseudonymizer pseudonymizer = new Sha256UserRegisteredPseudonymizer();

    private static String expectedSha256(String input) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    private static EventEnvelope userRegistered(String email, String fullName) {
        ObjectNode payload = JSON.createObjectNode()
                .put("userId", "usr-0007")
                .put("email", email)
                .put("fullName", fullName)
                .put("role", "user");
        return new EventEnvelope(
                UUID.fromString("0b1e7a52-1c0f-4f7a-9b51-0a6f1c2d3e01"),
                Instant.parse("2026-11-15T08:55:00.000Z"),
                "urbanmove.identity",
                "UserRegistered",
                "1.0.0",
                "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01",
                payload);
    }

    @Test
    void hashesAndStripsEmailAndFullNameFromUserRegistered() throws Exception {
        EventEnvelope envelope = userRegistered("laura@example.com", "Laura Santana");

        PiiPseudonymizer.PseudonymizationResult result = pseudonymizer.pseudonymize(envelope);

        assertTrue(result.piiPseudonymized());
        ObjectNode out = result.payload();
        assertFalse(out.has("email"), "email en claro debe eliminarse");
        assertFalse(out.has("fullName"), "fullName en claro debe eliminarse");
        assertEquals("usr-0007", out.get("userId").asText());
        assertEquals("user", out.get("role").asText());

        String emailHash = out.get("emailHash").asText();
        String fullNameHash = out.get("fullNameHash").asText();
        assertTrue(emailHash.matches("^[a-f0-9]{64}$"));
        assertTrue(fullNameHash.matches("^[a-f0-9]{64}$"));
        assertEquals(expectedSha256("laura@example.com"), emailHash);
        assertEquals(expectedSha256("Laura Santana"), fullNameHash);

        // No muta el payload original del envelope (raw/ debe quedar intacto)
        assertEquals("laura@example.com", envelope.payload().get("email").asText());
        assertEquals("Laura Santana", envelope.payload().get("fullName").asText());
    }

    @Test
    void normalizesEmailWithTrimAndLowercaseAndTrimsFullNamePreservingCase() throws Exception {
        PiiPseudonymizer.PseudonymizationResult normalized = pseudonymizer.pseudonymize(
                userRegistered("  Laura@EXAMPLE.com ", "  Laura Santana  "));
        PiiPseudonymizer.PseudonymizationResult canonical = pseudonymizer.pseudonymize(
                userRegistered("laura@example.com", "Laura Santana"));
        PiiPseudonymizer.PseudonymizationResult differentCaseName = pseudonymizer.pseudonymize(
                userRegistered("laura@example.com", "laura santana"));

        assertEquals(canonical.payload().get("emailHash").asText(),
                normalized.payload().get("emailHash").asText());
        assertEquals(canonical.payload().get("fullNameHash").asText(),
                normalized.payload().get("fullNameHash").asText());
        assertNotEquals(canonical.payload().get("fullNameHash").asText(),
                differentCaseName.payload().get("fullNameHash").asText());
        assertEquals(expectedSha256("laura@example.com"),
                Sha256UserRegisteredPseudonymizer.sha256Hex("laura@example.com"));
    }

    @Test
    void leavesNonPiiEventsUnchangedWithPseudonymizedFlagFalse() {
        ObjectNode payload = JSON.createObjectNode()
                .put("reservationId", "res-0123")
                .put("vehicleId", "veh-0042")
                .put("vehicleType", "SCOOTER")
                .put("userId", "usr-0007")
                .put("zoneId", "tafira")
                .put("expiresAt", "2026-11-15T09:15:00.000Z");
        EventEnvelope envelope = new EventEnvelope(
                UUID.fromString("2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03"),
                Instant.parse("2026-11-15T09:00:00.000Z"),
                "urbanmove.reservations",
                "VehicleReserved",
                "1.0.0",
                "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01",
                payload);

        PiiPseudonymizer.PseudonymizationResult result = pseudonymizer.pseudonymize(envelope);

        assertFalse(result.piiPseudonymized());
        assertEquals(payload, result.payload());
    }
}
