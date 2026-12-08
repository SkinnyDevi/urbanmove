package com.urbanmove.reservationexpiration.infrastructure.config;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.security.JwtSecretPolicy;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** Configuración inmutable de la Lambda reservation-expiration, leída de variables de entorno. */
public record LambdaConfig(
        URI reservationsUrl,
        String jwtSecret,
        Duration httpTimeout,
        int maxAttempts,
        BatchSize maxBatchSize,
        Duration safetyMargin) {

    public static final String SERVICE_SUBJECT = "svc-reservation-expiration";
    public static final int DEFAULT_HTTP_TIMEOUT_MS = 3_000;
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    public static final int DEFAULT_MAX_BATCH_SIZE = BatchSize.DEFAULT.value();
    public static final long DEFAULT_SAFETY_MARGIN_MS = 15_000L;

    public LambdaConfig {
        Objects.requireNonNull(reservationsUrl, "reservationsUrl");
        Objects.requireNonNull(jwtSecret, "jwtSecret");
        Objects.requireNonNull(httpTimeout, "httpTimeout");
        Objects.requireNonNull(maxBatchSize, "maxBatchSize");
        Objects.requireNonNull(safetyMargin, "safetyMargin");

        String scheme = reservationsUrl.getScheme();
        if (!reservationsUrl.isAbsolute()
                || scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || reservationsUrl.getHost() == null
                || reservationsUrl.getHost().isBlank()) {
            throw new IllegalArgumentException("RESERVATIONS_URL must be an absolute HTTP(S) URI");
        }
        JwtSecretPolicy.validate(jwtSecret);
        if (httpTimeout.compareTo(Duration.ofMillis(1)) < 0
                || httpTimeout.compareTo(Duration.ofSeconds(3)) > 0) {
            throw new IllegalArgumentException("HTTP_TIMEOUT_MS must be between 1 and 3000 (AGENTS.md 6.4)");
        }
        if (maxAttempts < 1 || maxAttempts > 5) {
            throw new IllegalArgumentException("MAX_ATTEMPTS must be between 1 and 5");
        }
        if (safetyMargin.isNegative()) {
            throw new IllegalArgumentException("SAFETY_MARGIN_MS must be >= 0");
        }
        Duration worstCaseBatch = RetryPolicy.worstCaseBatchDuration(maxAttempts, httpTimeout);
        if (worstCaseBatch.compareTo(safetyMargin) >= 0) {
            throw new IllegalArgumentException(
                    "SAFETY_MARGIN_MS (" + safetyMargin.toMillis()
                            + " ms) must strictly exceed worst-case batch duration ("
                            + worstCaseBatch.toMillis() + " ms)");
        }
    }

    public static LambdaConfig fromEnvironment(Map<String, String> env) {
        return new LambdaConfig(
                URI.create(required(env, "RESERVATIONS_URL").trim()),
                required(env, "JWT_SECRET"),
                Duration.ofMillis(parseLongOrDefault(env.get("HTTP_TIMEOUT_MS"), DEFAULT_HTTP_TIMEOUT_MS, "HTTP_TIMEOUT_MS")),
                parseIntOrDefault(env.get("MAX_ATTEMPTS"), DEFAULT_MAX_ATTEMPTS, "MAX_ATTEMPTS"),
                new BatchSize(parseIntOrDefault(env.get("MAX_BATCH_SIZE"), DEFAULT_MAX_BATCH_SIZE, "MAX_BATCH_SIZE")),
                Duration.ofMillis(parseLongOrDefault(env.get("SAFETY_MARGIN_MS"), DEFAULT_SAFETY_MARGIN_MS, "SAFETY_MARGIN_MS")));
    }

    @Override
    public String toString() {
        return "LambdaConfig[reservationsUrl=" + reservationsUrl
                + ", jwtSecret=[REDACTED]"
                + ", httpTimeout=" + httpTimeout
                + ", maxAttempts=" + maxAttempts
                + ", maxBatchSize=" + maxBatchSize.value()
                + ", safetyMargin=" + safetyMargin
                + "]";
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable " + name);
        }
        return value;
    }

    private static int parseIntOrDefault(String raw, int fallback, String name) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + name + ": " + raw, e);
        }
    }

    private static long parseLongOrDefault(String raw, long fallback, String name) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + name + ": " + raw, e);
        }
    }
}
