package com.urbanmove.reservations.infrastructure.config;

import com.urbanmove.reservations.infrastructure.security.JwtSecretPolicy;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración del servicio reservations, leída de variables de entorno sin exponer secretos. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpointUrl,
        String dynamoTable,
        boolean createTable,
        String eventsTopicArn,
        String eventsQueueUrl,
        int sqsWaitSeconds,
        String availabilityUrl,
        int reservationTtlMinutes,
        int listHistoryDays,
        String jwtSecret) {

    public static final String DEFAULT_SERVICE_NAME = "reservations-service";
    public static final int DEFAULT_PORT = 8080;
    public static final String DEFAULT_AWS_REGION = "us-east-1";
    public static final String DEFAULT_DYNAMO_TABLE = "urbanmove-reservations";
    public static final int DEFAULT_SQS_WAIT_SECONDS = 20;
    public static final int DEFAULT_RESERVATION_TTL_MINUTES = 15;
    public static final int DEFAULT_LIST_HISTORY_DAYS = 90;

    public ServiceConfig {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(dynamoTable, "dynamoTable");
        Objects.requireNonNull(eventsTopicArn, "eventsTopicArn");
        Objects.requireNonNull(eventsQueueUrl, "eventsQueueUrl");
        Objects.requireNonNull(availabilityUrl, "availabilityUrl");
        Objects.requireNonNull(jwtSecret, "jwtSecret");
        requireNotBlank(serviceName, "serviceName");
        requireBetween(port, 0, 65535, "Invalid port: " + port);
        requireNotBlank(awsRegion, "awsRegion");
        requireNotBlank(dynamoTable, "dynamoTable");
        requireNotBlank(eventsTopicArn, "eventsTopicArn");
        requireNotBlank(eventsQueueUrl, "eventsQueueUrl");
        requireBetween(sqsWaitSeconds, 0, 20, "SQS_WAIT_SECONDS must be between 0 and 20");
        requireNotBlank(availabilityUrl, "availabilityUrl");
        requireHttpUri(availabilityUrl, "AVAILABILITY_URL");
        requireAtLeastOne(reservationTtlMinutes, "RESERVATION_TTL_MINUTES");
        requireAtLeastOne(listHistoryDays, "LIST_HISTORY_DAYS");
        JwtSecretPolicy.validate(jwtSecret);
        awsEndpointUrl = blankToNull(awsEndpointUrl);
    }

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        return new ServiceConfig(
                DEFAULT_SERVICE_NAME,
                parseIntOrDefault(env.get("PORT"), DEFAULT_PORT, "PORT"),
                nonBlankOrDefault(env.get("AWS_REGION"), DEFAULT_AWS_REGION),
                blankToNull(env.get("AWS_ENDPOINT_URL")),
                nonBlankOrDefault(env.get("DYNAMODB_TABLE"), DEFAULT_DYNAMO_TABLE),
                Boolean.parseBoolean(nonBlankOrDefault(env.get("DYNAMODB_CREATE_TABLE"), "false")),
                required(env, "EVENTS_TOPIC_ARN"),
                required(env, "EVENTS_QUEUE_URL"),
                parseIntOrDefault(env.get("SQS_WAIT_SECONDS"), DEFAULT_SQS_WAIT_SECONDS, "SQS_WAIT_SECONDS"),
                required(env, "AVAILABILITY_URL"),
                parseIntOrDefault(
                        env.get("RESERVATION_TTL_MINUTES"),
                        DEFAULT_RESERVATION_TTL_MINUTES,
                        "RESERVATION_TTL_MINUTES"),
                parseIntOrDefault(
                        env.get("LIST_HISTORY_DAYS"),
                        DEFAULT_LIST_HISTORY_DAYS,
                        "LIST_HISTORY_DAYS"),
                required(env, "JWT_SECRET"));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpointUrl);
    }

    public URI availabilityUri() {
        return URI.create(availabilityUrl);
    }

    private static void requireNotBlank(String value, String name) {
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireBetween(int value, int min, int max, String message) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireAtLeastOne(int value, String name) {
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be >= 1");
        }
    }

    private static void requireHttpUri(String raw, String name) {
        URI parsed = URI.create(raw);
        String scheme = parsed.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || parsed.getHost() == null) {
            throw new IllegalArgumentException(name + " must be an absolute HTTP(S) URI");
        }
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

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable " + name);
        }
        return value;
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override
    public String toString() {
        return "ServiceConfig[serviceName=" + serviceName
                + ", port=" + port
                + ", awsRegion=" + awsRegion
                + ", awsEndpointUrl=" + awsEndpointUrl
                + ", dynamoTable=" + dynamoTable
                + ", createTable=" + createTable
                + ", eventsTopicArn=" + eventsTopicArn
                + ", eventsQueueUrl=" + eventsQueueUrl
                + ", sqsWaitSeconds=" + sqsWaitSeconds
                + ", availabilityUrl=" + availabilityUrl
                + ", reservationTtlMinutes=" + reservationTtlMinutes
                + ", listHistoryDays=" + listHistoryDays
                + ", jwtSecret=[REDACTED]]";
    }
}
