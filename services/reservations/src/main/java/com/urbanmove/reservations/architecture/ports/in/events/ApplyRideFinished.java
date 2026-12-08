package com.urbanmove.reservations.architecture.ports.in.events;

import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;
import java.util.UUID;

/** Puerto de entrada: aplicar de forma idempotente el evento `RideFinished` recibido del bus. */
public interface ApplyRideFinished {

    Result execute(Command command);

    /** Hecho validado `RideFinished` traducido desde el bus de eventos. */
    record Command(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            Instant finishedAt,
            UUID correlationId) {
    }

    /** Resultado sellado del procesamiento de `RideFinished`. */
    sealed interface Result
            permits Result.MarkerReleasedOrAbsent,
                    Result.MarkerOwnedByOtherRide,
                    Result.Duplicate {

        record MarkerReleasedOrAbsent() implements Result {
        }

        record MarkerOwnedByOtherRide() implements Result {
        }

        record Duplicate() implements Result {
        }
    }
}
