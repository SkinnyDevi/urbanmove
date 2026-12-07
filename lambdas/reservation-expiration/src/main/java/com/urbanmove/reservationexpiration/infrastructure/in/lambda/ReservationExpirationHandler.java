package com.urbanmove.reservationexpiration.infrastructure.in.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaComponents;
import com.urbanmove.reservationexpiration.infrastructure.config.LambdaConfig;
import java.util.Map;
import java.util.Objects;

/** Punto de entrada de la Lambda reservation-expiration (esqueleto Fase 1 sin lógica de negocio). */
public final class ReservationExpirationHandler implements RequestHandler<ScheduledEvent, Map<String, Object>> {

    private static final class Shared {
        static final LambdaComponents INSTANCE =
                LambdaComponents.create(LambdaConfig.fromEnvironment(System.getenv()));
    }

    private final LambdaComponents components;

    public ReservationExpirationHandler() {
        this(Shared.INSTANCE);
    }

    ReservationExpirationHandler(LambdaComponents components) {
        this.components = Objects.requireNonNull(components, "components");
    }

    @Override
    public Map<String, Object> handleRequest(ScheduledEvent event, Context context) {
        return Map.of("status", "scaffold");
    }
}
