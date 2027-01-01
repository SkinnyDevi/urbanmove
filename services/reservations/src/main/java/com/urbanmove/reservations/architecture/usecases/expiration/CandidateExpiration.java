package com.urbanmove.reservations.architecture.usecases.expiration;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.usecases.OutgoingEvents;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Caduca un candidato del barrido, o lo aparta si sus candados están rotos. */
final class CandidateExpiration {

    private final ExpirationWriter writer;
    private final EventDispatcher events;
    private final Supplier<UUID> eventIds;

    CandidateExpiration(ExpirationWriter writer, EventDispatcher events, Supplier<UUID> eventIds) {
        this.writer = writer;
        this.events = events;
        this.eventIds = eventIds;
    }

    /** Devuelve `true` solo si la ha caducado este barrido. */
    boolean expire(ActiveReservation candidate, Instant asOf) {
        return switch (candidate.expire(asOf)) {
            case TransitionResult.Transitioned<ReservationChange<ExpiredReservation>, Reservation.Action>(var change) ->
                    record(candidate, change);
            case TransitionResult.Rejected<ReservationChange<ExpiredReservation>, Reservation.Action> _ -> false;
        };
    }

    private boolean record(ActiveReservation candidate, ReservationChange<ExpiredReservation> change) {
        var outgoing = OutgoingEvents.wrap(change.events(), candidate.originCorrelationId(), eventIds);
        return switch (writer.expireForSweep(change.reservation(), candidate.version(), outgoing)) {
            case ExpirationWriter.ExpireOutcome.Expired _ -> published(outgoing);
            case ExpirationWriter.ExpireOutcome.BrokenHoldInvariant _ -> quarantined(candidate);
            // Ya cerrada, o en conflicto: la recoge el siguiente barrido.
            case ExpirationWriter.ExpireOutcome.AlreadyClosedOrModified _,
                    ExpirationWriter.ExpireOutcome.ConcurrentConflict _ -> false;
        };
    }

    private boolean published(List<EventDispatcher.OutgoingEvent> outgoing) {
        events.dispatchBestEffort(outgoing);
        return true;
    }

    /** La saca de la cabeza de `gsi1`, donde atascaría los barridos siguientes. */
    private boolean quarantined(ActiveReservation candidate) {
        writer.quarantineBrokenHold(candidate);
        return false;
    }
}
