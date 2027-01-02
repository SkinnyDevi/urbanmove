package com.urbanmove.identity.infrastructure.config;

import com.urbanmove.identity.infrastructure.security.JwtSecretPolicy;
import java.util.Map;

/** Configuración inmutable del servicio identity leída desde variables de entorno. */
public record ServiceConfig(
        String serviceName, int port, AwsConfig aws, int outboxRelaySeconds, String jwtSecret, SeedConfig seed) {

    private static final String DEFAULT_SERVICE_NAME = "identity-service";
    private static final int DEFAULT_PORT = 8080;
    private static final int DEFAULT_OUTBOX_RELAY_SECONDS = 5;

    public ServiceConfig {
        if (serviceName.isBlank()) {
            throw new IllegalArgumentException("serviceName must not be blank");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        if (outboxRelaySeconds < 1) {
            throw new IllegalArgumentException("OUTBOX_RELAY_SECONDS must be >= 1");
        }
        JwtSecretPolicy.validate(jwtSecret);
    }

    public static ServiceConfig fromEnvironment(Map<String, String> variables) {
        Environment env = new Environment(variables);
        return new ServiceConfig(
                DEFAULT_SERVICE_NAME,
                env.integer("PORT", DEFAULT_PORT),
                AwsConfig.from(env),
                env.integer("OUTBOX_RELAY_SECONDS", DEFAULT_OUTBOX_RELAY_SECONDS),
                env.required("JWT_SECRET"),
                SeedConfig.from(env));
    }

    @Override
    public String toString() {
        return "ServiceConfig[serviceName=" + serviceName
                + ", port=" + port
                + ", aws=" + aws
                + ", outboxRelaySeconds=" + outboxRelaySeconds
                + ", jwtSecret=REDACTED"
                + ", seed=" + seed
                + "]";
    }
}
