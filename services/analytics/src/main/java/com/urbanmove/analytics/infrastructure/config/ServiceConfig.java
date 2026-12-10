package com.urbanmove.analytics.infrastructure.config;

import com.urbanmove.analytics.infrastructure.security.JwtSecretPolicy;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración del servicio analytics, leída de variables de entorno sin exponer secretos. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpointUrl,
        String dynamoTable,
        boolean createTable,
        String jwtSecret) {

    public ServiceConfig {
        Objects.requireNonNull(serviceName, "serviceName");
        Objects.requireNonNull(awsRegion, "awsRegion");
        Objects.requireNonNull(dynamoTable, "dynamoTable");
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
        JwtSecretPolicy.validate(jwtSecret);
    }

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        Objects.requireNonNull(env, "env");
        return new ServiceConfig(
                "analytics-service",
                Integer.parseInt(env.getOrDefault("PORT", "8080")),
                env.getOrDefault("AWS_REGION", "us-east-1"),
                blankToNull(env.get("AWS_ENDPOINT_URL")),
                env.getOrDefault("DYNAMODB_TABLE", "urbanmove-analytics"),
                Boolean.parseBoolean(env.getOrDefault("DYNAMODB_CREATE_TABLE", "false")),
                required(env, "JWT_SECRET"));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpointUrl);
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
                + ", jwtSecret=[REDACTED]]";
    }
}
