package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.usecases.OutgoingEvents;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caduca en línea una reserva ya vencida que el barrido periódico todavía no ha cerrado. */
public final class InlineExpiration {

    private final ReservationReader reader;
    private final ExpirationWriter writer;
    private final EventDispatcher events;
    private final Supplier<UUID> eventIds;

    public InlineExpiration(
            ReservationReader reader, ExpirationWriter writer, EventDispatcher events, Supplier<UUID> eventIds) {
        this.reader = reader;
        this.writer = writer;
        this.events = events;
        this.eventIds = eventIds;
    }

    public void expireIfDue(ReservationId reservationId, Instant now) {
        if (reader.findById(reservationId) instanceof Lookup.Found<Reservation>(ActiveReservation active)) {
            expire(active, now);
        }
    }

    /** Vacío si aún no ha vencido o si otro proceso la modificó antes. */
    public Optional<ExpiredReservation> expire(ActiveReservation active, Instant now) {
        return switch (active.expire(now)) {
            case TransitionResult.Transitioned<ReservationChange<ExpiredReservation>, Reservation.Action>(var change) ->
                    record(active, change);
            case TransitionResult.Rejected<ReservationChange<ExpiredReservation>, Reservation.Action> _ ->
                    Optional.empty();
        };
    }

    private Optional<ExpiredReservation> record(
            ActiveReservation active, ReservationChange<ExpiredReservation> change) {
        var outgoing = OutgoingEvents.wrap(change.events(), active.originCorrelationId(), eventIds);
        if (writer.expire(change.reservation(), active.version(), outgoing)
                instanceof ExpirationWriter.ExpireOutcome.Expired) {
            events.dispatch(outgoing);
            return Optional.of(change.reservation());
        }
        return Optional.empty();
    }
}
