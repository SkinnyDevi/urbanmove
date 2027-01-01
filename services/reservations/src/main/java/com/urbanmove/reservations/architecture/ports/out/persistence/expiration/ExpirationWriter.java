package com.urbanmove.reservations.architecture.ports.out.persistence.expiration;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import java.util.List;

/** Puerto de salida transaccional para caducar reservas y apartar las que tienen los candados rotos. */
public interface ExpirationWriter {

    ExpireOutcome expire(
            ExpiredReservation expired, long expectedVersion, List<EventDispatcher.OutgoingEvent> events);

    /** Variante de `TX-EXP` para el barrido: sin reintentos de conflicto y con timeout acotado. */
    default ExpireOutcome expireForSweep(
            ExpiredReservation expired, long expectedVersion, List<EventDispatcher.OutgoingEvent> events) {
        return expire(expired, expectedVersion, events);
    }

    /** Mueve a cuarentena (`gsi1pk = BROKEN_HOLDS`) una reserva `ACTIVE` con invariante de HOLD rota. */
    void quarantineBrokenHold(ActiveReservation reservation);

    /** Resultado de `TX-EXP`. */
    sealed interface ExpireOutcome {

        record Expired() implements ExpireOutcome {}

        record AlreadyClosedOrModified() implements ExpireOutcome {}

        record BrokenHoldInvariant() implements ExpireOutcome {}

        record ConcurrentConflict() implements ExpireOutcome {}
    }
}
