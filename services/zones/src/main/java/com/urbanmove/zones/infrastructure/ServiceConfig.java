package com.urbanmove.zones.infrastructure;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Configuración del servicio, leída de variables de entorno. */
public record ServiceConfig(String serviceName, int port, String awsRegion, String awsEndpoint, String tableName,
                            boolean createTable, String jwtSecret, String seedFile) {
    public ServiceConfig {
        Objects.requireNonNull(serviceName);
        Objects.requireNonNull(awsRegion);
        Objects.requireNonNull(tableName);
        Objects.requireNonNull(jwtSecret);
        Objects.requireNonNull(seedFile);
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
    }

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        return new ServiceConfig(
                "zones-service",
                Integer.parseInt(env.getOrDefault("PORT", "8080")),
                env.getOrDefault("AWS_REGION", "us-east-1"),
                blankToNull(env.get("AWS_ENDPOINT_URL")),
                env.getOrDefault("DYNAMODB_TABLE", "urbanmove-zones"),
                Boolean.parseBoolean(env.getOrDefault("DYNAMODB_CREATE_TABLE", "false")),
                required(env, "JWT_SECRET"),
                env.getOrDefault("ZONES_SEED_FILE", "classpath:seed/zones.json"));
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpoint);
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
        return "ServiceConfig[serviceName=" + serviceName + ", port=" + port + ", awsRegion=" + awsRegion
                + ", awsEndpoint=" + awsEndpoint + ", tableName=" + tableName + ", createTable=" + createTable
                + ", seedFile=" + seedFile + "]";
    }
}
