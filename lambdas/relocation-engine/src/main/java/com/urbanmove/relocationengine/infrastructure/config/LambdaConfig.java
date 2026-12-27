package com.urbanmove.relocationengine.infrastructure.config;

import com.urbanmove.relocationengine.architecture.model.ParseResult;
import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Runtime configuration for {@code relocation-engine} loaded from environment variables. */
public record LambdaConfig(
        String analyticsTable,
        String eventsTopicArn,
        String awsRegion,
        Optional<URI> awsEndpoint,
        RelocationStrategyType relocationStrategy,
        int targetAvailableVehicles,
        int surplusReserve,
        int dedupTtlDays,
        Duration attemptTimeout,
        Duration callTimeout) {

    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(3);

    public LambdaConfig {
        requireText(analyticsTable, "ANALYTICS_TABLE");
        requireText(eventsTopicArn, "EVENTS_TOPIC_ARN");
        requireText(awsRegion, "AWS_REGION");
        Objects.requireNonNull(awsEndpoint, "awsEndpoint");
        Objects.requireNonNull(relocationStrategy, "relocationStrategy");
        Objects.requireNonNull(attemptTimeout, "attemptTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");

        if (targetAvailableVehicles < 1)
            throw new IllegalArgumentException("TARGET_AVAILABLE_VEHICLES must be >= 1");
        if (surplusReserve < 0)
            throw new IllegalArgumentException("SURPLUS_RESERVE must be >= 0");
        if (dedupTtlDays < 1)
            throw new IllegalArgumentException("DEDUP_TTL_DAYS must be >= 1");
        if (attemptTimeout.isZero() || attemptTimeout.isNegative() || attemptTimeout.compareTo(MAX_TIMEOUT) > 0)
            throw new IllegalArgumentException("ATTEMPT_TIMEOUT_MS must be between 1 and 3000 (AGENTS.md §6.4)");
        if (callTimeout.isZero() || callTimeout.isNegative() || callTimeout.compareTo(MAX_TIMEOUT) > 0)
            throw new IllegalArgumentException("CALL_TIMEOUT_MS must be between 1 and 3000 (AGENTS.md §6.4)");
        if (callTimeout.compareTo(attemptTimeout) < 0)
            throw new IllegalArgumentException("CALL_TIMEOUT_MS must be >= ATTEMPT_TIMEOUT_MS");
    }

    /** Parses and validates configuration from an environment variable map. */
    public static LambdaConfig fromEnvironment(Map<String, String> environment) {
        Objects.requireNonNull(environment, "environment");
        String endpointRaw = environment.get("AWS_ENDPOINT_URL");
        Optional<URI> endpoint = (endpointRaw == null || endpointRaw.isBlank())
                ? Optional.empty()
                : Optional.of(URI.create(endpointRaw.trim()));

        RelocationStrategyType strategy = parseStrategy(environment.getOrDefault("RELOCATION_STRATEGY", "THRESHOLD_RULE"));
        return new LambdaConfig(
                required(environment, "ANALYTICS_TABLE"),
                required(environment, "EVENTS_TOPIC_ARN"),
                environment.getOrDefault("AWS_REGION", "us-east-1"),
                endpoint,
                strategy,
                Integer.parseInt(environment.getOrDefault("TARGET_AVAILABLE_VEHICLES", "7")),
                Integer.parseInt(environment.getOrDefault("SURPLUS_RESERVE", "3")),
                Integer.parseInt(environment.getOrDefault("DEDUP_TTL_DAYS", "30")),
                Duration.ofMillis(Long.parseLong(environment.getOrDefault("ATTEMPT_TIMEOUT_MS", "2000"))),
                Duration.ofMillis(Long.parseLong(environment.getOrDefault("CALL_TIMEOUT_MS", "3000"))));
    }

    private static RelocationStrategyType parseStrategy(String rawStrategy) {
        return switch (RelocationStrategyType.parse(rawStrategy)) {
            case ParseResult.Valid<RelocationStrategyType> valid -> valid.value();
            case ParseResult.Invalid<RelocationStrategyType> invalid ->
                    throw new IllegalArgumentException("Invalid RELOCATION_STRATEGY: " + invalid.reason());
        };
    }

    private static String required(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Missing required environment variable " + name);
        return value.trim();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(name + " must not be blank");
    }
}
