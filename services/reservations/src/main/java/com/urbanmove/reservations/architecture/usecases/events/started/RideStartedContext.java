package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Contexto leído consistentemente en DynamoDB para evaluar todas las reglas de `RideStarted`. */
public record RideStartedContext(
        ApplyRideStarted.Command command,
        Instant now,
        RideMarkers markers,
        VehicleHold vehicleHold,
        Optional<HeldReservation> heldByVehicle,
        Optional<HeldReservation> heldByUser,
        Lookup<Reservation> referencedReservation) {

    public static final Duration OWN_HOLD_MAX_START_SKEW = Duration.ofSeconds(30);

    public boolean hasNewerActiveRide() {
        return markers.vehicleHasNewerRideThan(command.rideId(), command.startedAt());
    }

    public boolean isStaleFor(ActiveReservation reservation) {
        return hasNewerActiveRide() || markers.rideEndedBy(reservation.reservedAt());
    }

    public Optional<ActiveReservation> ownReservationOnVehicle() {
        return heldByVehicle
                .filter(held -> held.userId().equals(command.userId()))
                .map(HeldReservation::reservation);
    }

    public Optional<ActiveReservation> othersReservationOnVehicle() {
        return heldByVehicle
                .filter(held -> !held.userId().equals(command.userId()))
                .map(HeldReservation::reservation);
    }

    public Optional<ActiveReservation> ownReservationOnAnotherVehicle() {
        return heldByUser
                .filter(held -> !held.vehicleId().equals(command.vehicleId()))
                .map(HeldReservation::reservation);
    }

    public boolean reservedTooLateToConvert(ActiveReservation reservation) {
        return reservation.reservedAt().isAfter(command.startedAt().plus(OWN_HOLD_MAX_START_SKEW));
    }

    /** Reserva que R3a convierte; R4 y R5 la consultan sin depender del orden de evaluación. */
    public Optional<ActiveReservation> reservationToConvert() {
        return ownReservationOnVehicle()
                .filter(reservation -> !isStaleFor(reservation) && !reservedTooLateToConvert(reservation));
    }

    /** Instante de cierre que nunca precede a la reserva, aunque los relojes discrepen. */
    public Instant closingInstantOf(ActiveReservation reservation) {
        return now.isBefore(reservation.reservedAt()) ? reservation.reservedAt() : now;
    }

    /** Guarda A1: si el vehículo estaba libre, la transacción exige que lo siga estando (no protege `USER#HOLD`, N2). */
    public Optional<VehicleId> vehicleThatMustStayFree() {
        boolean obsolete = markers.rideEnded() || hasNewerActiveRide();
        return !obsolete && vehicleHold instanceof EmptyHold(var vehicleId) ? Optional.of(vehicleId) : Optional.empty();
    }
}
