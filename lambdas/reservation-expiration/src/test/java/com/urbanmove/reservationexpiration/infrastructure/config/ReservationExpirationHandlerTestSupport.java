package com.urbanmove.reservationexpiration.infrastructure.config;

/** Puente de test en el paquete config para instanciar el handler mediante su constructor de paquete. */
public final class ReservationExpirationHandlerTestSupport {

    private ReservationExpirationHandlerTestSupport() {
    }

    public static ReservationExpirationHandler createHandler(LambdaComponents components) {
        return new ReservationExpirationHandler(components);
    }
}
