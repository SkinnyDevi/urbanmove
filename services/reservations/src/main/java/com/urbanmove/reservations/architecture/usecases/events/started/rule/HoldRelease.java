package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationChange;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.usecases.OutgoingEvents;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;
import java.util.UUID;
import java.util.function.Supplier;

/** Cierra un apartado incompatible con el viaje: lo compensa si seguía vigente al empezar y, si no, lo caduca. */
final class HoldRelease {

    private final Supplier<UUID> eventIds;

    HoldRelease(Supplier<UUID> eventIds) {
        this.eventIds = eventIds;
    }

    void release(
            ActiveReservation reservation,
            CancellationReason reason,
            RideStartedContext context,
            RideStartedPlanAccumulator plan) {
        if (reservation.isExpiredAt(context.command().startedAt())) {
            expire(reservation, context, plan);
        } else {
            compensate(reservation, reason, context, plan);
        }
    }

    private void compensate(
            ActiveReservation reservation,
            CancellationReason reason,
            RideStartedContext context,
            RideStartedPlanAccumulator plan) {
        ApplyRideStarted.Command command = context.command();
        if (reservation.compensate(reason, context.closingInstantOf(reservation), command.startedAt())
                instanceof TransitionResult.Transitioned<ReservationChange<CancelledReservation>, Reservation.Action>(
                        var change)) {
            plan.addCompensation(new RideStartedEffect.CompensateReservation(
                    change.reservation(), reservation.version(), outgoing(change, command.correlationId())));
        }
    }

    private void expire(
            ActiveReservation reservation, RideStartedContext context, RideStartedPlanAccumulator plan) {
        if (reservation.expire(context.command().startedAt())
                instanceof TransitionResult.Transitioned<ReservationChange<ExpiredReservation>, Reservation.Action>(
                        var change)) {
            plan.addExpiration(new RideStartedEffect.ExpireReservation(
                    change.reservation(), reservation.version(), outgoing(change, reservation.originCorrelationId())));
        }
    }

    private EventDispatcher.OutgoingEvent outgoing(ReservationChange<?> change, UUID correlationId) {
        return OutgoingEvents.wrap(change.events(), correlationId, eventIds).getFirst();
    }
}
