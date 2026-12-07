package com.urbanmove.reservationexpiration.infrastructure.in.lambda;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaComponents;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReservationExpirationHandlerScaffoldTest {

    @Test
    void rejectsNullComponents() {
        assertThrows(NullPointerException.class, () -> new ReservationExpirationHandler(null));
    }

    @Test
    void packageConstructorAcceptsComponentsAndHandleRequestReturnsScaffoldStatus() {
        LambdaConfig config = new LambdaConfig(
                URI.create("http://reservations:8080"),
                "test-only-secret-with-at-least-32-bytes!!",
                Duration.ofMillis(500),
                3,
                50,
                Duration.ofSeconds(15));
        ReservationExpirationHandler handler = new ReservationExpirationHandler(LambdaComponents.create(config));

        Map<String, Object> response = handler.handleRequest(new ScheduledEvent(), null);

        assertEquals(Map.of("status", "scaffold"), response);
    }
}
