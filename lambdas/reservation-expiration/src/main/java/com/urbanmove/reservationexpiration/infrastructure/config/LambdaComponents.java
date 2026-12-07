package com.urbanmove.reservationexpiration.infrastructure.config;

import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.http.ServiceTokenIssuer;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Objects;

/** Composición mínima por contenedor de la Lambda reservation-expiration (lazy singleton). */
public record LambdaComponents(
        LambdaConfig config,
        HttpClient http,
        ServiceTokenIssuer tokenIssuer,
        RetryPolicy retryPolicy) {

    public LambdaComponents {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(http, "http");
        Objects.requireNonNull(tokenIssuer, "tokenIssuer");
        Objects.requireNonNull(retryPolicy, "retryPolicy");
    }

    public static LambdaComponents create(LambdaConfig config) {
        Objects.requireNonNull(config, "config");
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(config.httpTimeout())
                .build();
        ServiceTokenIssuer tokenIssuer = new ServiceTokenIssuer(
                config.jwtSecret(),
                LambdaConfig.SERVICE_SUBJECT,
                Clock.systemUTC());
        RetryPolicy retryPolicy = RetryPolicy.withRandomJitter(config.maxAttempts());
        return new LambdaComponents(config, http, tokenIssuer, retryPolicy);
    }
}
