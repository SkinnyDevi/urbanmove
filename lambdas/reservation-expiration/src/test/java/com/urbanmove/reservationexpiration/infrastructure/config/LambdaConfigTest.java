package com.urbanmove.reservationexpiration.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LambdaConfigTest {

    private static final String VALID_URL = "http://reservations:8080";
    private static final String VALID_SECRET = "test-only-secret-with-at-least-32-bytes!!";

    @Test
    void loadsDefaultsWhenOptionalVariablesAreOmitted() {
        LambdaConfig config = LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET));

        assertEquals(URI.create(VALID_URL), config.reservationsUrl());
        assertEquals(VALID_SECRET, config.jwtSecret());
        assertEquals(Duration.ofMillis(3000), config.httpTimeout());
        assertEquals(3, config.maxAttempts());
        assertEquals(new BatchSize(50), config.maxBatchSize());
        assertEquals(Duration.ofMillis(15000), config.safetyMargin());
        assertEquals("svc-reservation-expiration", LambdaConfig.SERVICE_SUBJECT);
    }

    @Test
    void parsesCustomValuesWithinValidRanges() {
        // MAX_ATTEMPTS=5, HTTP_TIMEOUT_MS=1 -> worstCase = 5*1 + (200+400+800+1600) = 3005 ms -> SAFETY_MARGIN_MS=3006
        LambdaConfig config = LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "https://api.urbanmove.local/reservations",
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "1",
                "MAX_ATTEMPTS", "5",
                "MAX_BATCH_SIZE", "200",
                "SAFETY_MARGIN_MS", "3006"));

        assertEquals(URI.create("https://api.urbanmove.local/reservations"), config.reservationsUrl());
        assertEquals(Duration.ofMillis(1), config.httpTimeout());
        assertEquals(5, config.maxAttempts());
        assertEquals(new BatchSize(200), config.maxBatchSize());
        assertEquals(Duration.ofMillis(3006), config.safetyMargin());
    }

    @Test
    void rejectsConfigurationWhenWorstCaseBatchIsGreaterThanOrEqualToSafetyMarginM1() {
        // 3 * 3000 + 200 + 400 = 9600 ms
        Duration worstCase3 = RetryPolicy.worstCaseBatchDuration(3, Duration.ofMillis(3000));
        assertEquals(Duration.ofMillis(9600), worstCase3);

        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "3000",
                "MAX_ATTEMPTS", "3",
                "SAFETY_MARGIN_MS", "9600")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "3000",
                "MAX_ATTEMPTS", "5",
                "SAFETY_MARGIN_MS", "15000")));

        // Exactamente worstCase + 1 ms es válido
        LambdaConfig accepted = LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "3000",
                "MAX_ATTEMPTS", "3",
                "SAFETY_MARGIN_MS", "9601"));
        assertEquals(Duration.ofMillis(9601), accepted.safetyMargin());
    }

    @Test
    void rejectsMissingOrBlankRequiredVariables() {
        assertThrows(IllegalStateException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalStateException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "   ",
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalStateException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL)));
        assertThrows(IllegalStateException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", "  ")));
    }

    @Test
    void rejectsInvalidReservationsUri() {
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "/relative/path",
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "ftp://reservations:8080",
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "http:///no-host",
                "JWT_SECRET", VALID_SECRET)));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", "not a valid uri",
                "JWT_SECRET", VALID_SECRET)));
    }

    @Test
    void rejectsShortJwtSecret() {
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", "too-short-secret")));
    }

    @Test
    void rejectsOutOfRangeNumericSettings() {
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "0")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "HTTP_TIMEOUT_MS", "3001")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "MAX_ATTEMPTS", "0")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "MAX_ATTEMPTS", "6")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "MAX_BATCH_SIZE", "0")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "MAX_BATCH_SIZE", "201")));
        assertThrows(IllegalArgumentException.class, () -> LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET,
                "SAFETY_MARGIN_MS", "-1")));
    }

    @Test
    void toStringRedactsJwtSecret() {
        LambdaConfig config = LambdaConfig.fromEnvironment(Map.of(
                "RESERVATIONS_URL", VALID_URL,
                "JWT_SECRET", VALID_SECRET));

        String text = config.toString();
        assertFalse(text.contains(VALID_SECRET));
        assertTrue(text.contains("jwtSecret=[REDACTED]"));
    }
}
