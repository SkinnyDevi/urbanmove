package com.urbanmove.reservationexpiration.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Pruebas de composición de LambdaComponents y del constructor de paquete de ReservationExpirationHandler. */
final class LambdaComponentsTest {

    @Test
    void handlerRejectsNullComponents() {
        assertThrows(NullPointerException.class, () -> new ReservationExpirationHandler(null));
    }

    @Test
    void createsCompleteGraphFromValidConfig() {
        LambdaConfig config = new LambdaConfig(
                URI.create("http://reservations:8080"),
                "test-only-secret-with-at-least-32-bytes!!",
                Duration.ofMillis(500),
                3,
                new BatchSize(50),
                Duration.ofSeconds(15));

        LambdaComponents components = LambdaComponents.create(config);

        assertNotNull(components.objectMapper());
        assertNotNull(components.http());
        assertNotNull(components.tokenIssuer());
        assertNotNull(components.retryPolicy());
        assertNotNull(components.reservationsClient());
        assertNotNull(components.useCase());
        assertNotNull(components.adapter());
        assertNotNull(new ReservationExpirationHandler(components));
    }
}
