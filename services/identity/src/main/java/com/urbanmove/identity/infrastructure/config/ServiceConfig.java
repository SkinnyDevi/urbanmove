package com.urbanmove.identity.infrastructure.config;

import com.urbanmove.identity.infrastructure.security.JwtSecretPolicy;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración inmutable del servicio identity leída desde variables de entorno. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpointUrl,
        String dynamoTable,
        boolean createTable,
        String eventsTopicArn,
        int outboxRelaySeconds,
        String jwtSecret,
        String seedUsersFile,
        String seedUsersPassword) {

    public static final String DEFAULT_SERVICE_NAME = "identity-service";
    public static final int DEFAULT_PORT = 8080;
    public static final String DEFAULT_AWS_REGION = "us-east-1";
    public static final String DEFAULT_DYNAMO_TABLE = "urbanmove-identity";
    public static final int DEFAULT_OUTBOX_RELAY_SECONDS = 5;
    public static final String DEFAULT_SEED_USERS_FILE = "classpath:seed/users.json";

    public ServiceConfig {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(dynamoTable, "dynamoTable");
        Objects.requireNonNull(eventsTopicArn, "eventsTopicArn");
        Objects.requireNonNull(jwtSecret, "jwtSecret");
        Objects.requireNonNull(seedUsersFile, "seedUsersFile");
        if (serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName must not be blank");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        if (awsRegion.isBlank()) {
            throw new IllegalArgumentException("AWS_REGION must not be blank");
        }
        if (dynamoTable.isBlank()) {
            throw new IllegalArgumentException("DYNAMODB_TABLE must not be blank");
        }
        if (eventsTopicArn.isBlank()) {
            throw new IllegalArgumentException("EVENTS_TOPIC_ARN must not be blank");
        }
        if (outboxRelaySeconds < 1) {
            throw new IllegalArgumentException("OUTBOX_RELAY_SECONDS must be >= 1");
        }
        JwtSecretPolicy.validate(jwtSecret);
        if (seedUsersFile.isBlank()) {
            throw new IllegalArgumentException("SEED_USERS_FILE must not be blank");
        }
        awsEndpointUrl = blankToNull(awsEndpointUrl);
        seedUsersPassword = blankToNull(seedUsersPassword);
    }

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        return new ServiceConfig(
                DEFAULT_SERVICE_NAME,
                parsePort(env.get("PORT")),
                nonBlankOrDefault(env.get("AWS_REGION"), DEFAULT_AWS_REGION),
                blankToNull(env.get("AWS_ENDPOINT_URL")),
                nonBlankOrDefault(env.get("DYNAMODB_TABLE"), DEFAULT_DYNAMO_TABLE),
                Boolean.parseBoolean(nonBlankOrDefault(env.get("DYNAMODB_CREATE_TABLE"), "false")),
                required(env, "EVENTS_TOPIC_ARN"),
                parsePositiveInt(env.get("OUTBOX_RELAY_SECONDS"), DEFAULT_OUTBOX_RELAY_SECONDS, "OUTBOX_RELAY_SECONDS"),
                required(env, "JWT_SECRET"),
                nonBlankOrDefault(env.get("SEED_USERS_FILE"), DEFAULT_SEED_USERS_FILE),
                blankToNull(env.get("SEED_USERS_PASSWORD")));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpointUrl);
    }

    public Optional<String> seedPassword() {
        return Optional.ofNullable(seedUsersPassword);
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
                + ", outboxRelaySeconds=" + outboxRelaySeconds
                + ", jwtSecret=REDACTED"
                + ", seedUsersFile=" + seedUsersFile
                + ", seedUsersPassword=" + (seedUsersPassword == null ? "<none>" : "REDACTED")
                + "]";
    }

    private static int parsePort(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid PORT: " + raw, e);
        }
    }

    private static int parsePositiveInt(String raw, int fallback, String name) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed < 1) {
                throw new IllegalArgumentException(name + " must be >= 1");
            }
            return parsed;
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
}
