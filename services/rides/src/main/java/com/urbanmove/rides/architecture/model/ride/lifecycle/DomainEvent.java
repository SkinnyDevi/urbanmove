package com.urbanmove.rides.architecture.model.ride.lifecycle;

import java.time.Instant;

/** Eventos de dominio emitidos por el agregado `Ride`. */
public sealed interface DomainEvent {

    Instant occurredAt();

    /** Inicio de viaje (`RideStarted`). */
    record RideStarted(RideDetails details, Instant occurredAt) implements DomainEvent {}

    /** Fin de viaje (`RideFinished`) con duración y coste preliminar calculados. */
    record RideFinished(RideDetails details, RideCompletion completion, Instant occurredAt) implements DomainEvent {}
}
