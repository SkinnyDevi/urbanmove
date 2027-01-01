package com.urbanmove.reservations.architecture.ports.out.persistence.ride;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;
import java.util.UUID;

/** Puerto de salida transaccional para aplicar los eventos de viaje una sola vez por `eventId`. */
public interface RideEventWriter {

    RideStartedOutcome applyRideStarted(RideStartedPlan plan);

    RideFinishedOutcome applyRideFinished(
            UUID eventId, RideId rideId, VehicleId vehicleId, Instant finishedAt, Instant processedAt);

    /** Resultado de `TX-RIDE-STARTED`. */
    sealed interface RideStartedOutcome {

        record Applied() implements RideStartedOutcome {}

        record Duplicate() implements RideStartedOutcome {}

        record ActiveRideMarkerConflict() implements RideStartedOutcome {}

        record HoldStateConflict() implements RideStartedOutcome {}
    }

    /** Resultado de `TX-RIDE-FINISHED`. */
    sealed interface RideFinishedOutcome {

        /** Transacción completa aplicada: el marcador de este viaje se borró o no existía. */
        record MarkerReleasedOrAbsent() implements RideFinishedOutcome {}

        /** Lápida escrita sin borrar el marcador porque pertenece a otro viaje. */
        record MarkerOwnedByOtherRide() implements RideFinishedOutcome {}

        record Duplicate() implements RideFinishedOutcome {}
    }
}
