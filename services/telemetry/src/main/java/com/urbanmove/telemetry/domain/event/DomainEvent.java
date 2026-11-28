package com.urbanmove.telemetry.domain.event;

import java.time.Instant;

/** Evento de dominio registrado por la telemetría de un vehículo. */
public sealed interface DomainEvent permits VehicleBatteryLow {

    String eventType();

    Instant occurredAt();
}
