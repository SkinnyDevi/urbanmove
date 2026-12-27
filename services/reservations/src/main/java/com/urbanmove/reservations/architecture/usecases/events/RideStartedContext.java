package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Contexto leído consistentemente en DynamoDB para evaluar todas las reglas de `RideStarted`. */
public record RideStartedContext(
        ApplyRideStarted.Command command,
        Instant now,
        boolean includeActiveRideMarker,
        Lookup<ReservationReader.EndedRideTombstone> endedRide,
        Lookup<ReservationReader.ActiveRideMarker> currentActiveRide,
        VehicleHold vehicleHold,
        Lookup<Reservation> vehicleHoldReservation,
        Lookup<ReservationReader.UserHold> userHold,
        Lookup<Reservation> userHoldReservation,
        Lookup<Reservation> referencedReservation) {

    public static final Duration OWN_HOLD_MAX_START_SKEW = Duration.ofSeconds(30);

    public boolean hasNewerActiveRide() {
        return currentActiveRide instanceof Lookup.Found<ReservationReader.ActiveRideMarker>(var marker)
                && !marker.rideId().equals(command.rideId())
                && !marker.startedAt().isBefore(command.startedAt());
    }

    public boolean isStaleForReservation(Reservation reservation) {
        if (hasNewerActiveRide()) {
            return true;
        }
        return endedRide instanceof Lookup.Found<ReservationReader.EndedRideTombstone>(var ended)
                && !ended.finishedAt().isAfter(reservation.reservedAt());
    }

    public boolean isEventObsoleteForGuard() {
        return endedRide instanceof Lookup.Found<?> || hasNewerActiveRide();
    }

    /** Predicado puro «R3a aplica», compartido por R3a, R4 y R5 sin depender del orden de evaluación. */
    public Optional<Reservation.Active> ownVehicleHoldConversionCandidate() {
        if (!(vehicleHold instanceof VehicleHold.Active vh)
                || !vh.userId().equals(command.userId())) {
            return Optional.empty();
        }
        if (!(vehicleHoldReservation instanceof Lookup.Found<Reservation>(Reservation.Active active))) {
            return Optional.empty();
        }
        if (isStaleForReservation(active)
                || active.reservedAt().isAfter(command.startedAt().plus(OWN_HOLD_MAX_START_SKEW))) {
            return Optional.empty();
        }
        return Optional.of(active);
    }

    public boolean willConvertOwnVehicleHold() {
        return ownVehicleHoldConversionCandidate().isPresent();
    }

    public Optional<ReservationId> ownVehicleHoldConvertedReservationId() {
        return ownVehicleHoldConversionCandidate().map(Reservation.Active::reservationId);
    }
}
