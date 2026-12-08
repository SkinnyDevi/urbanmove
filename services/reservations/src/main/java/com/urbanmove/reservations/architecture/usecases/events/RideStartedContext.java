package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Instant;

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
}
