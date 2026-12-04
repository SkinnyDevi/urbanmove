package com.urbanmove.history.infrastructure;

import java.util.Map;
import java.util.Optional;

/** Configuración del servicio, leída de variables de entorno. */
public record ServiceConfig(
        String serviceName,
        int port,
        String awsRegion,
        String awsEndpoint,
        String tableName,
        boolean createTable,
        String eventsQueueUrl,
        int pollWaitSeconds,
        String jwtSecret) {

    public static ServiceConfig fromEnvironment(Map<String, String> env) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public Optional<String> endpoint() {
        return Optional.ofNullable(awsEndpoint);
    }
}
