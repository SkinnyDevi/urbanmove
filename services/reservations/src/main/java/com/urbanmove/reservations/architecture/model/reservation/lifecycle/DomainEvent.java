package com.urbanmove.reservations.architecture.model.reservation.lifecycle;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import java.time.Instant;
import java.util.Optional;

/** Eventos de dominio emitidos por el agregado `Reservation`. */
public sealed interface DomainEvent {

    ReservationDetails details();

    Instant occurredAt();

    /** Reserva creada sobre un vehículo disponible (`VehicleReserved`). */
    record VehicleReserved(ReservationDetails details, Instant occurredAt) implements DomainEvent {}

    /** Reserva cancelada por el usuario o por compensación del sistema (`ReservationCancelled`). */
    record ReservationCancelled(ReservationDetails details, Optional<CancellationReason> reason, Instant occurredAt)
            implements DomainEvent {}

    /** Reserva caducada al superar su ventana de vigencia (`ReservationExpired`). */
    record ReservationExpired(ReservationDetails details, Instant expiredAt, Instant occurredAt)
            implements DomainEvent {}
}
