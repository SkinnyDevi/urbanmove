package com.urbanmove.reservationexpiration.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient;
import com.urbanmove.reservationexpiration.architecture.usecases.expiration.RunExpirationSweepUseCase;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.in.lambda.ExpirationEventAdapter;
import com.urbanmove.reservationexpiration.infrastructure.out.reservations.HttpReservationsExpirationClient;
import com.urbanmove.reservationexpiration.infrastructure.security.ServiceTokenIssuer;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/** Composición por contenedor de la Lambda reservation-expiration (lazy singleton). */
public record LambdaComponents(
        LambdaConfig config,
        ObjectMapper objectMapper,
        HttpClient http,
        ServiceTokenIssuer tokenIssuer,
        RetryPolicy retryPolicy,
        ReservationsExpirationClient reservationsClient,
        RunExpirationSweep useCase,
        ExpirationEventAdapter adapter) {

    public LambdaComponents {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(objectMapper, "objectMapper");
        Objects.requireNonNull(http, "http");
        Objects.requireNonNull(tokenIssuer, "tokenIssuer");
        Objects.requireNonNull(retryPolicy, "retryPolicy");
        Objects.requireNonNull(reservationsClient, "reservationsClient");
        Objects.requireNonNull(useCase, "useCase");
        Objects.requireNonNull(adapter, "adapter");
    }

    public static LambdaComponents create(LambdaConfig config) {
        Objects.requireNonNull(config, "config");
        ObjectMapper objectMapper = new ObjectMapper();
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(config.httpTimeout())
                .build();
        ServiceTokenIssuer tokenIssuer = new ServiceTokenIssuer(
                config.jwtSecret(),
                LambdaConfig.SERVICE_SUBJECT,
                Clock.systemUTC());
        RetryPolicy retryPolicy = RetryPolicy.withRandomJitter(config.maxAttempts());
        ReservationsExpirationClient reservationsClient = new HttpReservationsExpirationClient(
                http,
                config.reservationsUrl(),
                config.httpTimeout(),
                tokenIssuer,
                retryPolicy,
                objectMapper);
        RunExpirationSweep useCase = new RunExpirationSweepUseCase(
                reservationsClient,
                config.safetyMargin());
        ExpirationEventAdapter adapter = new ExpirationEventAdapter(
                useCase,
                config.maxBatchSize(),
                UUID::randomUUID);
        return new LambdaComponents(
                config,
                objectMapper,
                http,
                tokenIssuer,
                retryPolicy,
                reservationsClient,
                useCase,
                adapter);
    }
}
