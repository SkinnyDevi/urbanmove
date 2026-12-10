package com.urbanmove.rides.infrastructure.config;

import com.urbanmove.rides.infrastructure.security.JwtSecretPolicy;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración del servicio `rides`, leída de variables de entorno sin exponer secretos. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpointUrl,
        String dynamoTable,
        boolean createTable,
        String eventsTopicArn,
        String reservationsUrl,
        String availabilityUrl,
        String zonesUrl,
        String jwtSecret) {

    public static final String DEFAULT_SERVICE_NAME = "rides-service";
    public static final int DEFAULT_PORT = 8080;
    public static final String DEFAULT_AWS_REGION = "us-east-1";
    public static final String DEFAULT_DYNAMO_TABLE = "urbanmove-rides";

    public ServiceConfig {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(dynamoTable, "dynamoTable");
        Objects.requireNonNull(eventsTopicArn, "eventsTopicArn");
        Objects.requireNonNull(reservationsUrl, "reservationsUrl");
        Objects.requireNonNull(availabilityUrl, "availabilityUrl");
        Objects.requireNonNull(zonesUrl, "zonesUrl");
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
        validateHttpUri(reservationsUrl, "RESERVATIONS_URL");
        validateHttpUri(availabilityUrl, "AVAILABILITY_URL");
        validateHttpUri(zonesUrl, "ZONES_URL");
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
                required(env, "RESERVATIONS_URL"),
                required(env, "AVAILABILITY_URL"),
                required(env, "ZONES_URL"),
                required(env, "JWT_SECRET"));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpointUrl);
    }

    public URI reservationsUri() {
        return URI.create(reservationsUrl);
    }

    public URI availabilityUri() {
        return URI.create(availabilityUrl);
    }

    public URI zonesUri() {
        return URI.create(zonesUrl);
    }

    private static void validateHttpUri(String raw, String name) {
        if (raw.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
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
                + ", reservationsUrl=" + reservationsUrl
                + ", availabilityUrl=" + availabilityUrl
                + ", zonesUrl=" + zonesUrl
                + ", jwtSecret=[REDACTED]]";
    }
}
