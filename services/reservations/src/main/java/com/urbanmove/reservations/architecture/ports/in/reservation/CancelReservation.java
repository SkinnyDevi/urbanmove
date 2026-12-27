package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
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
            UUID correlationId) {
    }

    /** Resultado sellado de la cancelación de reserva. */
    sealed interface Result
            permits Result.Cancelled,
                    Result.Replayed,
                    Result.NotFound,
                    Result.Forbidden,
                    Result.InvalidState,
                    Result.IdempotencyKeyReused,
                    Result.ConcurrentConflict {

        record Cancelled(Reservation.Cancelled reservation) implements Result {
        }

        record Replayed(Reservation reservation) implements Result {
        }

        record NotFound() implements Result {
        }

        record Forbidden() implements Result {
        }

        record InvalidState(Reservation current, Reservation.Action action, String reason) implements Result {
        }

        record IdempotencyKeyReused() implements Result {
        }

        record ConcurrentConflict() implements Result {
        }
    }
}
