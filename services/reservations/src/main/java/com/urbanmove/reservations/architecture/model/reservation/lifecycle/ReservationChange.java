package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import java.util.List;

/** Nuevo estado de una reserva junto con los eventos de dominio que ha generado. */
public record ReservationChange<R extends Reservation>(R reservation, List<DomainEvent> events) {

    public ReservationChange {
        events = List.copyOf(events);
    }
}
