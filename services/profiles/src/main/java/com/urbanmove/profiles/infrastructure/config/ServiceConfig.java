package com.urbanmove.profiles.infrastructure.config;

import com.urbanmove.profiles.infrastructure.security.JwtSecretPolicy;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración del servicio profiles, leída de variables de entorno sin exponer secretos. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpointUrl,
        String dynamoTable,
        boolean createTable,
        String eventsQueueUrl,
        int sqsWaitSeconds,
        String zonesUrl,
        String jwtSecret) {

    public ServiceConfig {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(dynamoTable, "dynamoTable");
        Objects.requireNonNull(eventsQueueUrl, "eventsQueueUrl");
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
        if (eventsQueueUrl.isBlank()) {
            throw new IllegalArgumentException("eventsQueueUrl must not be blank");
        }
        if (sqsWaitSeconds < 0 || sqsWaitSeconds > 20) {
            throw new IllegalArgumentException("SQS_WAIT_SECONDS must be between 0 and 20");
        }
        if (zonesUrl.isBlank()) {
            throw new IllegalArgumentException("zonesUrl must not be blank");
        }
        URI parsedZones = URI.create(zonesUrl);
        if (parsedZones.getScheme() == null || parsedZones.getHost() == null) {
            throw new IllegalArgumentException("ZONES_URL must be an absolute HTTP(S) URI");
        }
        JwtSecretPolicy.validate(jwtSecret);
    }

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        return new ServiceConfig(
                "profiles-service",
                Integer.parseInt(env.getOrDefault("PORT", "8080")),
                env.getOrDefault("AWS_REGION", "us-east-1"),
                blankToNull(env.get("AWS_ENDPOINT_URL")),
                env.getOrDefault("DYNAMODB_TABLE", "urbanmove-profiles"),
                Boolean.parseBoolean(env.getOrDefault("DYNAMODB_CREATE_TABLE", "false")),
                required(env, "EVENTS_QUEUE_URL"),
                Integer.parseInt(env.getOrDefault("SQS_WAIT_SECONDS", "20")),
                required(env, "ZONES_URL"),
                required(env, "JWT_SECRET"));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpointUrl);
    }

    public URI zonesUri() {
        return URI.create(zonesUrl);
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable " + name);
        }
        return value;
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
                + ", eventsQueueUrl=" + eventsQueueUrl
                + ", sqsWaitSeconds=" + sqsWaitSeconds
                + ", zonesUrl=" + zonesUrl
                + ", jwtSecret=[REDACTED]]";
    }
}
