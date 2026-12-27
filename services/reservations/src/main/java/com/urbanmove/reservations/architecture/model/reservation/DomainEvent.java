package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.Optional;

/** Eventos de dominio emitidos por el agregado `Reservation`. */
public sealed interface DomainEvent
        permits DomainEvent.VehicleReserved, DomainEvent.ReservationCancelled, DomainEvent.ReservationExpired {

    ReservationId reservationId();

    Instant occurredAt();

    /** Reserva creada sobre un vehículo disponible (`VehicleReserved`). */
    record VehicleReserved(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant expiresAt,
            Instant occurredAt) implements DomainEvent {
    }

    /** Reserva cancelada por el usuario o por compensación del sistema (`ReservationCancelled`). */
    record ReservationCancelled(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Optional<CancellationReason> reason,
            Instant occurredAt) implements DomainEvent {
    }

    /** Reserva caducada al superar su ventana de vigencia (`ReservationExpired`). */
    record ReservationExpired(
            ReservationId reservationId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId zoneId,
            Instant reservedAt,
            Instant expiredAt,
            Instant occurredAt) implements DomainEvent {
    }
}
