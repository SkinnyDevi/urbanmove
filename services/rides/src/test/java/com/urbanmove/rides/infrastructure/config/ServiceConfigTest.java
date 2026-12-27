package com.urbanmove.rides.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class ServiceConfigTest {

    private static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";

    @Test
    void loadsDefaultsAndRedactsSecretInToString() {
        ServiceConfig cfg = ServiceConfig.fromEnvironment(baseEnv());
        assertEquals("rides-service", cfg.serviceName());
        assertEquals(8080, cfg.port());
        assertEquals("us-east-1", cfg.awsRegion());
        assertEquals("urbanmove-rides", cfg.dynamoTable());
        assertFalse(cfg.createTable());
        assertFalse(cfg.toString().contains(SECRET));
        assertTrue(cfg.toString().contains("[REDACTED]"));
    }

    @Test
    void rejectsMissingRequiredVariablesAndInvalidUrls() {
        Map<String, String> missingZones = new HashMap<>(baseEnv());
        missingZones.remove("ZONES_URL");
        assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(missingZones));

        Map<String, String> badUrl = new HashMap<>(baseEnv());
        badUrl.put("RESERVATIONS_URL", "ftp://invalid");
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(badUrl));
    }

    private static Map<String, String> baseEnv() {
        return Map.of(
                "EVENTS_TOPIC_ARN", "arn:aws:sns:us-east-1:000000000000:urbanmove-domain-events",
                "RESERVATIONS_URL", "http://reservations:8080",
                "AVAILABILITY_URL", "http://availability:8080",
                "ZONES_URL", "http://zones:8080",
                "JWT_SECRET", SECRET);
    }
}
