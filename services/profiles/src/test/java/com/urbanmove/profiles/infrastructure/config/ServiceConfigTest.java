package com.urbanmove.profiles.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Tests unitarios de ServiceConfig: valores por defecto, validación estricta y redacción de JWT_SECRET. */
final class ServiceConfigTest {

    private static final String VALID_SECRET = "test-only-secret-with-at-least-32-bytes!!";

    @Test
    void readsDefaultsAndRequiredVariablesFromEnvironment() {
        Map<String, String> env = Map.of(
                "EVENTS_QUEUE_URL", "http://localstack:4566/000000000000/profiles-queue",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", VALID_SECRET);

        ServiceConfig config = ServiceConfig.fromEnvironment(env);

        assertEquals("profiles-service", config.serviceName());
        assertEquals(8080, config.port());
        assertEquals("us-east-1", config.awsRegion());
        assertTrue(config.endpoint().isEmpty());
        assertEquals("urbanmove-profiles", config.dynamoTable());
        assertFalse(config.createTable());
        assertEquals("http://localstack:4566/000000000000/profiles-queue", config.eventsQueueUrl());
        assertEquals(20, config.sqsWaitSeconds());
        assertEquals("http://zones:8080", config.zonesUrl());
    }

    @Test
    void rejectsMissingRequiredVariables() {
        Map<String, String> base = new HashMap<>(Map.of(
                "EVENTS_QUEUE_URL", "http://localstack:4566/000000000000/profiles-queue",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", VALID_SECRET));

        for (String required : new String[] {"EVENTS_QUEUE_URL", "ZONES_URL", "JWT_SECRET"}) {
            Map<String, String> missing = new HashMap<>(base);
            missing.remove(required);
            assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(missing));
        }
    }

    @Test
    void rejectsJwtSecretShorterThan32CharactersOrBytes() {
        Map<String, String> shortAscii = Map.of(
                "EVENTS_QUEUE_URL", "http://localstack:4566/000000000000/profiles-queue",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", "too-short-secret");
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(shortAscii));

        // 20 caracteres multibyte (> 32 bytes UTF-8, pero < 32 caracteres) también debe rechazarse.
        Map<String, String> shortMultibyte = Map.of(
                "EVENTS_QUEUE_URL", "http://localstack:4566/000000000000/profiles-queue",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", "éééééééééééééééééééé");
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(shortMultibyte));
    }

    @Test
    void toStringRedactsJwtSecret() {
        ServiceConfig config = ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_QUEUE_URL", "http://localstack:4566/000000000000/profiles-queue",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", VALID_SECRET));

        String rendered = config.toString();
        assertFalse(rendered.contains(VALID_SECRET));
        assertTrue(rendered.contains("[REDACTED]"));
    }
}
