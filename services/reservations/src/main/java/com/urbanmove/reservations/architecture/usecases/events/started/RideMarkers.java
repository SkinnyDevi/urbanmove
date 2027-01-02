package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Instant;

/** Lo que ya se sabe del viaje y del vehículo al consumir `RideStarted`, aunque los eventos lleguen desordenados. */
public record RideMarkers(
        boolean writable,
        Lookup<ReservationReader.EndedRideTombstone> endedRide,
        Lookup<ReservationReader.ActiveRideMarker> activeRide) {

    public boolean rideEnded() {
        return endedRide instanceof Lookup.Found<ReservationReader.EndedRideTombstone>;
    }

    /** El viaje del evento ya había terminado cuando se reservó en `reservedAt`. */
    public boolean rideEndedBy(Instant reservedAt) {
        return endedRide instanceof Lookup.Found<ReservationReader.EndedRideTombstone>(var ended)
                && !ended.finishedAt().isAfter(reservedAt);
    }

    public boolean vehicleHasNewerRideThan(RideId rideId, Instant startedAt) {
        return activeRide instanceof Lookup.Found<ReservationReader.ActiveRideMarker>(var marker)
                && !marker.rideId().equals(rideId)
                && !marker.startedAt().isBefore(startedAt);
    }
}
