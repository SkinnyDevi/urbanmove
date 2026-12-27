package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;

/** Puerto de entrada: consultar una reserva por identificador con expiración perezosa. */
public interface GetReservation {

    Result execute(Command command);

    /** Orden de consulta de reserva por identificador. */
    record Command(Caller caller, ReservationId reservationId) {
    }

    /** Resultado sellado de la consulta de reserva. */
    sealed interface Result permits Result.Found, Result.NotFound, Result.Forbidden {

        record Found(Reservation reservation) implements Result {
        }

        record NotFound() implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
