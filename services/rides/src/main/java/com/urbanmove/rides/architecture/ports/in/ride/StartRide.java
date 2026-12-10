package com.urbanmove.rides.architecture.ports.in.ride;

import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada para iniciar un viaje (`POST /rides`). */
public interface StartRide {

    Outcome execute(Command command);

    record Command(
            Caller.Human caller,
            VehicleId vehicleId,
            Optional<ReservationId> reservationId,
            UUID idempotencyKey,
            UUID correlationId) {
    }

    sealed interface Outcome
            permits Outcome.Started,
                    Outcome.AlreadyStarted,
                    Outcome.IdempotencyKeyReused,
                    Outcome.ReservationNotFound,
                    Outcome.ReservationForbidden,
                    Outcome.ReservationNotActive,
                    Outcome.ReservationVehicleMismatch,
                    Outcome.VehicleNotFound,
                    Outcome.VehicleNotAvailable,
                    Outcome.ActiveRideExists,
                    Outcome.ConcurrentConflict,
                    Outcome.DependencyUnavailable {

        record Started(Ride.Active ride) implements Outcome {
        }

        record AlreadyStarted(Ride ride) implements Outcome {
        }

        record IdempotencyKeyReused() implements Outcome {
        }

        record ReservationNotFound(ReservationId reservationId) implements Outcome {
        }

        record ReservationForbidden(ReservationId reservationId) implements Outcome {
        }

        record ReservationNotActive(ReservationId reservationId, String currentState) implements Outcome {
        }

        record ReservationVehicleMismatch(ReservationId reservationId, VehicleId expectedVehicleId)
                implements Outcome {
        }

        record VehicleNotFound(VehicleId vehicleId) implements Outcome {
        }

        record VehicleNotAvailable(VehicleId vehicleId, Optional<VehicleState> currentState)
                implements Outcome {
        }

        record ActiveRideExists(UserId userId, Optional<RideId> existingRideId) implements Outcome {
        }

        record ConcurrentConflict() implements Outcome {
        }

        record DependencyUnavailable(String service) implements Outcome {
        }
    }
}
