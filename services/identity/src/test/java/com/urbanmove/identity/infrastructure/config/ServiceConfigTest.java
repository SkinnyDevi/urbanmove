package com.urbanmove.identity.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ServiceConfigTest {

    private static final String VALID_SECRET = "super-secret-jwt-key-at-least-32-chars!";
    private static final String TOPIC_ARN = "arn:aws:sns:us-east-1:000000000000:urbanmove-domain-events";

    @Test
    void appliesDefaultsFromMinimalEnvironment() {
        ServiceConfig config = ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET));

        assertEquals("identity-service", config.serviceName());
        assertEquals(8080, config.port());
        assertEquals("us-east-1", config.awsRegion());
        assertEquals(Optional.empty(), config.endpoint());
        assertEquals("urbanmove-identity", config.dynamoTable());
        assertFalse(config.createTable());
        assertEquals(TOPIC_ARN, config.eventsTopicArn());
        assertEquals(5, config.outboxRelaySeconds());
        assertEquals("classpath:seed/users.json", config.seedUsersFile());
        assertEquals(Optional.empty(), config.seedPassword());
    }

    @Test
    void readsAndValidatesOutboxRelaySeconds() {
        ServiceConfig custom = ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "OUTBOX_RELAY_SECONDS", "30"));
        assertEquals(30, custom.outboxRelaySeconds());

        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "OUTBOX_RELAY_SECONDS", "0")));
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "OUTBOX_RELAY_SECONDS", "-5")));
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "OUTBOX_RELAY_SECONDS", "not-a-number")));
    }

    @Test
    void rejectsMissingRequiredVariables() {
        assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN)));
    }

    @Test
    void rejectsJwtSecretShorterThan32CharsOr32Utf8Bytes() {
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", "short-secret-under-32-bytes")));
        assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", "€".repeat(11))));
    }

    @Test
    void toStringRedactsJwtSecretAndSeedUsersPassword() {
        String seedPassword = "DemoSeedPassword2026!";
        ServiceConfig config = ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "SEED_USERS_PASSWORD", seedPassword));

        String rendered = config.toString();
        assertFalse(rendered.contains(VALID_SECRET), "toString must not leak JWT_SECRET");
        assertFalse(rendered.contains(seedPassword), "toString must not leak SEED_USERS_PASSWORD");
        assertTrue(rendered.contains("jwtSecret=REDACTED"));
        assertTrue(rendered.contains("seedUsersPassword=REDACTED"));
        assertTrue(rendered.contains("outboxRelaySeconds=5"));
    }
}
