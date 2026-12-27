package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import java.time.Instant;
import java.util.Optional;

/** Eventos de dominio emitidos por el agregado `Ride`. */
public sealed interface DomainEvent permits DomainEvent.RideStarted, DomainEvent.RideFinished {

    RideId rideId();

    Instant occurredAt();

    /** Inicio de viaje (`RideStarted`); `reservationId` es vacío si se inició sin reserva. */
    record RideStarted(
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            Optional<ReservationId> reservationId,
            ZoneId originZoneId,
            Instant startedAt,
            Instant occurredAt) implements DomainEvent {
    }

    /** Fin de viaje (`RideFinished`) con duración y coste preliminar calculados. */
    record RideFinished(
            RideId rideId,
            VehicleId vehicleId,
            VehicleType vehicleType,
            UserId userId,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            Instant startedAt,
            Instant finishedAt,
            long durationSeconds,
            Optional<DistanceKm> distanceKm,
            Money preliminaryCost,
            Instant occurredAt) implements DomainEvent {
    }
}
