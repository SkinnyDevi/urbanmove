package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada: crear una reserva de 15 minutos sobre un vehículo disponible. */
public interface CreateReservation {

    Result execute(Command command);

    /** Orden de creación de reserva con clave de idempotencia y correlación. */
    record Command(Caller caller, VehicleId vehicleId, UUID idempotencyKey, UUID correlationId) {}

    /** Resultado sellado de la creación de reserva. */
    sealed interface Result {

        record Created(ActiveReservation reservation) implements Result {}

        record Replayed(Reservation reservation) implements Result {}

        record Forbidden() implements Result {}

        record VehicleNotFound(VehicleId vehicleId) implements Result {}

        record VehicleNotAvailable(VehicleId vehicleId, Optional<VehicleState> currentState) implements Result {}

        record ActiveReservationExists(UserId userId, Optional<ReservationId> existingReservationId) implements Result {}

        record IdempotencyKeyReused() implements Result {}

        record ConcurrentConflict() implements Result {}

        record DependencyUnavailable() implements Result {}
    }
}
