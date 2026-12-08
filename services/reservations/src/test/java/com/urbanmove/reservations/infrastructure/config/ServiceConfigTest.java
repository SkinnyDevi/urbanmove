package com.urbanmove.reservations.infrastructure.config;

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
    private static final String TOPIC_ARN = "arn:aws:sns:us-east-1:000000000000:urbanmove-events";
    private static final String QUEUE_URL = "http://localstack:4566/000000000000/reservations-queue";
    private static final String AVAILABILITY_URL = "http://availability:8080";

    @Test
    void readsDefaultsAndRequiredVariablesFromEnvironment() {
        Map<String, String> env = Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "EVENTS_QUEUE_URL", QUEUE_URL,
                "AVAILABILITY_URL", AVAILABILITY_URL,
                "JWT_SECRET", VALID_SECRET);

        ServiceConfig config = ServiceConfig.fromEnvironment(env);

        assertEquals("reservations-service", config.serviceName());
        assertEquals(8080, config.port());
        assertEquals("us-east-1", config.awsRegion());
        assertTrue(config.endpoint().isEmpty());
        assertEquals("urbanmove-reservations", config.dynamoTable());
        assertFalse(config.createTable());
        assertEquals(TOPIC_ARN, config.eventsTopicArn());
        assertEquals(QUEUE_URL, config.eventsQueueUrl());
        assertEquals(20, config.sqsWaitSeconds());
        assertEquals(AVAILABILITY_URL, config.availabilityUrl());
        assertEquals(15, config.reservationTtlMinutes());
        assertEquals(90, config.listHistoryDays());
    }

    @Test
    void rejectsMissingRequiredVariables() {
        Map<String, String> base = baseEnv();

        for (String required : new String[] {
                "EVENTS_TOPIC_ARN", "EVENTS_QUEUE_URL", "AVAILABILITY_URL", "JWT_SECRET"}) {
            Map<String, String> missing = new HashMap<>(base);
            missing.remove(required);
            assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(missing));
        }
    }

    @Test
    void rejectsInvalidAvailabilityUrl() {
        for (String invalidUrl : new String[] {"/relative/path", "availability:8080", "ftp://availability:8080"}) {
            Map<String, String> env = baseEnv();
            env.put("AVAILABILITY_URL", invalidUrl);
            assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(env));
        }
    }

    @Test
    void validatesAndReadsReservationTtlMinutes() {
        Map<String, String> valid = baseEnv();
        valid.put("RESERVATION_TTL_MINUTES", "30");
        assertEquals(30, ServiceConfig.fromEnvironment(valid).reservationTtlMinutes());

        for (String invalidTtl : new String[] {"0", "-5", "abc"}) {
            Map<String, String> invalid = baseEnv();
            invalid.put("RESERVATION_TTL_MINUTES", invalidTtl);
            assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(invalid));
        }
    }

    @Test
    void validatesAndReadsListHistoryDays() {
        Map<String, String> valid = baseEnv();
        valid.put("LIST_HISTORY_DAYS", "30");
        assertEquals(30, ServiceConfig.fromEnvironment(valid).listHistoryDays());

        for (String invalidDays : new String[] {"0", "-1", "xyz"}) {
            Map<String, String> invalid = baseEnv();
            invalid.put("LIST_HISTORY_DAYS", invalidDays);
            assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(invalid));
        }
    }

    @Test
    void rejectsJwtSecretShorterThan32CharactersOrBytes() {
        Map<String, String> shortAscii = baseEnv();
        shortAscii.put("JWT_SECRET", "too-short-secret");
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(shortAscii));

        // 20 caracteres multibyte (> 32 bytes UTF-8, pero < 32 caracteres) también debe rechazarse.
        Map<String, String> shortMultibyte = baseEnv();
        shortMultibyte.put("JWT_SECRET", "éééééééééééééééééééé");
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(shortMultibyte));
    }

    @Test
    void toStringRedactsJwtSecret() {
        ServiceConfig config = ServiceConfig.fromEnvironment(baseEnv());

        String rendered = config.toString();
        assertFalse(rendered.contains(VALID_SECRET));
        assertTrue(rendered.contains("[REDACTED]"));
    }

    private static Map<String, String> baseEnv() {
        return new HashMap<>(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "EVENTS_QUEUE_URL", QUEUE_URL,
                "AVAILABILITY_URL", AVAILABILITY_URL,
                "JWT_SECRET", VALID_SECRET));
    }
}
