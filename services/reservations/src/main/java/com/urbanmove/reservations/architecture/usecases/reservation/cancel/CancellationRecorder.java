package com.urbanmove.reservations.architecture.usecases.reservation.cancel;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import java.time.Instant;
import java.util.List;

/** Guarda la cancelación, publica sus eventos y explica por qué no se pudo guardar. */
final class CancellationRecorder {

    private final CancellationReplay replay;
    private final CancellationRefusal refusal;
    private final ReservationWriter writer;
    private final EventDispatcher events;

    CancellationRecorder(
            CancellationReplay replay, CancellationRefusal refusal, ReservationWriter writer, EventDispatcher events) {
        this.replay = replay;
        this.refusal = refusal;
        this.writer = writer;
        this.events = events;
    }

    CancelReservation.Result record(
            CancelledReservation cancelled,
            long expectedVersion,
            IdempotentRequest request,
            List<EventDispatcher.OutgoingEvent> outgoing,
            Instant now) {
        var idempotencyRecord = request.recordFor(cancelled.reservationId());
        return switch (writer.cancel(cancelled, expectedVersion, now, request.key(), idempotencyRecord, outgoing)) {
            case ReservationWriter.CancelOutcome.Cancelled _ -> cancelled(cancelled, outgoing);
            case ReservationWriter.CancelOutcome.IdempotencyKeyConflict _ ->
                    replay.of(request).orElseGet(CancelReservation.Result.IdempotencyKeyReused::new);
            case ReservationWriter.CancelOutcome.StateOrVersionConflict _ ->
                    refusal.afterConflict(cancelled.reservationId(), cancelled.cancellationReason());
            case ReservationWriter.CancelOutcome.ConcurrentConflict _ ->
                    new CancelReservation.Result.ConcurrentConflict();
        };
    }

    private CancelReservation.Result cancelled(
            CancelledReservation cancelled, List<EventDispatcher.OutgoingEvent> outgoing) {
        events.dispatch(outgoing);
        return new CancelReservation.Result.Cancelled(cancelled);
    }
}
