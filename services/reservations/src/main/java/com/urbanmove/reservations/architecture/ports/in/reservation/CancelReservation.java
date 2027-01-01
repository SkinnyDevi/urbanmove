package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada: cancelar voluntariamente una reserva activa del propio usuario. */
public interface CancelReservation {

    Result execute(Command command);

    /** Orden de cancelación con motivo opcional, clave de idempotencia y correlación. */
    record Command(
            Caller caller,
            ReservationId reservationId,
            Optional<CancellationReason> reason,
            UUID idempotencyKey,
            UUID correlationId) {}

    /** Resultado sellado de la cancelación de reserva. */
    sealed interface Result {

        record Cancelled(CancelledReservation reservation) implements Result {}

        record Replayed(Reservation reservation) implements Result {}

        record NotFound() implements Result {}

        record Forbidden() implements Result {}

        record InvalidState(Reservation current, Reservation.Action action, String reason) implements Result {}

        record IdempotencyKeyReused() implements Result {}

        record ConcurrentConflict() implements Result {}
    }
}
