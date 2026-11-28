package com.urbanmove.acquisitions.domain.event;

import java.time.Instant;

/** Evento de dominio registrado por una compra. */
public sealed interface DomainEvent permits VehiclePurchased {

    String eventType();

    Instant occurredAt();
}
