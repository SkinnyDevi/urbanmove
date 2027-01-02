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
        assertEquals("us-east-1", config.aws().region());
        assertEquals(Optional.empty(), config.aws().endpoint());
        assertEquals("urbanmove-identity", config.aws().dynamoTable());
        assertFalse(config.aws().createTable());
        assertEquals(TOPIC_ARN, config.aws().eventsTopicArn());
        assertEquals(5, config.outboxRelaySeconds());
        assertEquals("classpath:seed/users.json", config.seed().seedUsersFile());
        assertEquals(Optional.empty(), config.seed().seedUsersPassword());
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

        assertEquals(
                "SeedConfig[seedUsersFile=classpath:seed/users.json, seedUsersPassword=REDACTED]",
                config.seed().toString());
        assertEquals(
                "SeedConfig[seedUsersFile=users.json, seedUsersPassword=<none>]",
                new SeedConfig("users.json", Optional.empty()).toString());
    }

    @Test
    void blankVariablesCountAsMissingAndTextIsTrimmed() {
        ServiceConfig config = ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", TOPIC_ARN,
                "JWT_SECRET", VALID_SECRET,
                "PORT", " 9090 ",
                "AWS_REGION", " eu-west-1 ",
                "AWS_ENDPOINT_URL", "  ",
                "DYNAMODB_TABLE", " ",
                "DYNAMODB_CREATE_TABLE", " true ",
                "SEED_USERS_PASSWORD", " "));

        assertEquals(9090, config.port());
        assertEquals("eu-west-1", config.aws().region());
        assertEquals(Optional.empty(), config.aws().endpoint());
        assertEquals("urbanmove-identity", config.aws().dynamoTable());
        assertTrue(config.aws().createTable());
        assertEquals(Optional.empty(), config.seed().seedUsersPassword());
        assertThrows(IllegalStateException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                "EVENTS_TOPIC_ARN", " ",
                "JWT_SECRET", VALID_SECRET)));
    }

    @Test
    void rejectsPortsThatAreNotNumbersOrAreOutOfRange() {
        for (String port : new String[] {"http", "-1", "65536"}) {
            assertThrows(IllegalArgumentException.class, () -> ServiceConfig.fromEnvironment(Map.of(
                    "EVENTS_TOPIC_ARN", TOPIC_ARN,
                    "JWT_SECRET", VALID_SECRET,
                    "PORT", port)), port);
        }
    }
}
