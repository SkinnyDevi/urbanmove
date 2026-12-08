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
        if (serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName must not be blank");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        if (awsRegion.isBlank()) {
            throw new IllegalArgumentException("awsRegion must not be blank");
        }
        if (dynamoTable.isBlank()) {
            throw new IllegalArgumentException("dynamoTable must not be blank");
        }
        if (eventsTopicArn.isBlank()) {
            throw new IllegalArgumentException("eventsTopicArn must not be blank");
        }
        if (eventsQueueUrl.isBlank()) {
            throw new IllegalArgumentException("eventsQueueUrl must not be blank");
        }
        if (sqsWaitSeconds < 0 || sqsWaitSeconds > 20) {
            throw new IllegalArgumentException("SQS_WAIT_SECONDS must be between 0 and 20");
        }
        if (availabilityUrl.isBlank()) {
            throw new IllegalArgumentException("availabilityUrl must not be blank");
        }
        URI parsedAvailability = URI.create(availabilityUrl);
        String scheme = parsedAvailability.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || parsedAvailability.getHost() == null) {
            throw new IllegalArgumentException("AVAILABILITY_URL must be an absolute HTTP(S) URI");
        }
        if (reservationTtlMinutes < 1) {
            throw new IllegalArgumentException("RESERVATION_TTL_MINUTES must be >= 1");
        }
        if (listHistoryDays < 1) {
            throw new IllegalArgumentException("LIST_HISTORY_DAYS must be >= 1");
        }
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
