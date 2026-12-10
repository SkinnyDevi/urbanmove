package com.urbanmove.datamartsbuilder.infrastructure.config;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración de la Lambda datamarts-builder leída de variables de entorno. */
public record LambdaConfig(
        String datalakeBucket,
        String analyticsTable,
        String awsRegion,
        Optional<URI> awsEndpoint,
        int dedupTtlDays,
        Duration attemptTimeout,
        Duration callTimeout,
        Duration safetyMargin) {

    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(3);

    public LambdaConfig {
        requireText(datalakeBucket, "DATALAKE_BUCKET");
        requireText(analyticsTable, "ANALYTICS_TABLE");
        requireText(awsRegion, "AWS_REGION");
        Objects.requireNonNull(awsEndpoint, "awsEndpoint");
        if (dedupTtlDays < 1) {
            throw new IllegalArgumentException("DEDUP_TTL_DAYS must be at least 1");
        }

        Objects.requireNonNull(attemptTimeout, "attemptTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");
        Objects.requireNonNull(safetyMargin, "safetyMargin");
        if (attemptTimeout.isZero() || attemptTimeout.isNegative() || attemptTimeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("ATTEMPT_TIMEOUT_MS must be between 1 and 3000 (AGENTS.md §6.4)");
        }
        if (callTimeout.isZero() || callTimeout.isNegative() || callTimeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("CALL_TIMEOUT_MS must be between 1 and 3000 (AGENTS.md §6.4)");
        }
        if (callTimeout.compareTo(attemptTimeout) < 0) {
            throw new IllegalArgumentException("CALL_TIMEOUT_MS must be >= ATTEMPT_TIMEOUT_MS");
        }
        if (safetyMargin.isNegative()) {
            throw new IllegalArgumentException("SAFETY_MARGIN_MS must be non-negative");
        }
    }

    public static LambdaConfig fromEnvironment(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        String endpointRaw = env.get("AWS_ENDPOINT_URL");
        Optional<URI> endpoint = (endpointRaw == null || endpointRaw.isBlank())
                ? Optional.empty()
                : Optional.of(URI.create(endpointRaw.trim()));

        return new LambdaConfig(
                required(env, "DATALAKE_BUCKET"),
                required(env, "ANALYTICS_TABLE"),
                env.getOrDefault("AWS_REGION", "us-east-1"),
                endpoint,
                Integer.parseInt(env.getOrDefault("DEDUP_TTL_DAYS", "30")),
                Duration.ofMillis(Long.parseLong(env.getOrDefault("ATTEMPT_TIMEOUT_MS", "2000"))),
                Duration.ofMillis(Long.parseLong(env.getOrDefault("CALL_TIMEOUT_MS", "3000"))),
                Duration.ofMillis(Long.parseLong(env.getOrDefault("SAFETY_MARGIN_MS", "15000"))));
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable " + name);
        }
		
        return value.trim();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
