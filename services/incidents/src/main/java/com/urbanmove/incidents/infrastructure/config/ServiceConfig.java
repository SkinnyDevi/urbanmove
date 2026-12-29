package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import java.net.URI;
import java.util.Map;
import java.util.Optional;

/** Configuración del servicio; al mostrarla, el secreto sale oculto. */
public record ServiceConfig(
        int port,
        String awsRegion,
        Optional<URI> awsEndpoint,
        String table,
        boolean createTable,
        ServiceUrl availability,
        ServiceUrl maintenance,
        JwtSecret jwtSecret) {

    private static final int DEFAULT_PORT = 8080;
    private static final String DEFAULT_REGION = "us-east-1";

    /** Falla con el nombre de la primera variable que falte o no sea válida. */
    public static ServiceConfig fromEnvironment(Map<String, String> environment) {
        EnvironmentVariables variables = new EnvironmentVariables(environment);
        return new ServiceConfig(
                variables.port("PORT", DEFAULT_PORT),
                variables.optional("AWS_REGION").orElse(DEFAULT_REGION),
                variables.optionalUrl("AWS_ENDPOINT_URL"),
                variables.optional("DYNAMODB_TABLE").orElse(IncidentsTable.DEFAULT_NAME),
                variables.flag("DYNAMODB_CREATE_TABLE"),
                new ServiceUrl(variables.requiredUrl("AVAILABILITY_URL")),
                new ServiceUrl(variables.requiredUrl("MAINTENANCE_URL")),
                new JwtSecret(variables.required("JWT_SECRET")));
    }
}
