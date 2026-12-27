package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada: crear una reserva de 15 minutos sobre un vehículo disponible. */
public interface CreateReservation {

    Result execute(Command command);

    /** Orden de creación de reserva con clave de idempotencia y correlación. */
    record Command(Caller caller, VehicleId vehicleId, UUID idempotencyKey, UUID correlationId) {
    }

    /** Resultado sellado de la creación de reserva. */
    sealed interface Result
            permits Result.Created,
                    Result.Replayed,
                    Result.Forbidden,
                    Result.VehicleNotFound,
                    Result.VehicleNotAvailable,
                    Result.ActiveReservationExists,
                    Result.IdempotencyKeyReused,
                    Result.ConcurrentConflict,
                    Result.DependencyUnavailable {

        record Created(Reservation.Active reservation) implements Result {
        }

        record Replayed(Reservation reservation) implements Result {
        }

        record Forbidden() implements Result {
        }

        record VehicleNotFound(VehicleId vehicleId) implements Result {
        }

        record VehicleNotAvailable(VehicleId vehicleId, Optional<VehicleState> currentState) implements Result {
        }

        record ActiveReservationExists(UserId userId, Optional<ReservationId> existingReservationId) implements Result {
        }

        record IdempotencyKeyReused() implements Result {
        }

        record ConcurrentConflict() implements Result {
        }

        record DependencyUnavailable() implements Result {
        }
    }
}
