package com.urbanmove.rides.architecture.model.ride.lifecycle;

import java.util.List;

/** Nuevo estado de un viaje junto con los eventos de dominio que ha generado. */
public record RideChange<R extends Ride>(R ride, List<DomainEvent> events) {

    public RideChange {
        events = List.copyOf(events);
    }
}
