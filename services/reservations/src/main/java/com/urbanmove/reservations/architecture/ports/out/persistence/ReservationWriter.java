package com.urbanmove.reservations.architecture.ports.out.persistence;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Puerto de salida transaccional para crear y cancelar reservas junto con sus candados, su clave y su outbox. */
public interface ReservationWriter {

    CreateOutcome create(
            ActiveReservation reservation,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    CancelOutcome cancel(
            CancelledReservation cancelled,
            long expectedVersion,
            Instant now,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events);

    /** Resultado de `TX-CREATE`. */
    sealed interface CreateOutcome {

        record Created() implements CreateOutcome {}

        record IdempotencyKeyConflict() implements CreateOutcome {}

        record VehicleInUseConflict() implements CreateOutcome {}

        record VehicleHoldConflict() implements CreateOutcome {}

        record UserHoldConflict() implements CreateOutcome {}

        record ConcurrentConflict() implements CreateOutcome {}
    }

    /** Resultado de `TX-CANCEL`. */
    sealed interface CancelOutcome {

        record Cancelled() implements CancelOutcome {}

        record IdempotencyKeyConflict() implements CancelOutcome {}

        record StateOrVersionConflict() implements CancelOutcome {}

        record ConcurrentConflict() implements CancelOutcome {}
    }
}
