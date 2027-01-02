package com.urbanmove.reservations.architecture.usecases.events.started;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Acumulador mutable de los efectos tipados y avisos de auditoría producidos por las reglas `RideStartedRule`. */
public final class RideStartedPlanAccumulator {

    private Optional<RideStartedPlan.ActiveRideWrite> activeRideWrite = Optional.empty();
    private Optional<ReservationId> convertedReservationId = Optional.empty();
    private final List<ReservationId> compensatedReservationIds = new ArrayList<>();
    private final List<ReservationId> expiredReservationIds = new ArrayList<>();
    private final List<RideStartedEffect> effects = new ArrayList<>();
    private final List<EventDispatcher.OutgoingEvent> outgoingEvents = new ArrayList<>();
    private final List<String> auditWarnings = new ArrayList<>();

    public void writeActiveRideMarker(RideStartedPlan.ActiveRideWrite write) {
        this.activeRideWrite = Optional.of(write);
    }

    public void addConversion(RideStartedEffect.ConvertReservation effect) {
        effects.add(effect);
        convertedReservationId = Optional.of(effect.converted().reservationId());
    }

    public void addCompensation(RideStartedEffect.CompensateReservation effect) {
        effects.add(effect);
        outgoingEvents.add(effect.event());
        compensatedReservationIds.add(effect.cancelled().reservationId());
    }

    public void addExpiration(RideStartedEffect.ExpireReservation effect) {
        effects.add(effect);
        outgoingEvents.add(effect.event());
        expiredReservationIds.add(effect.expired().reservationId());
    }

    public void addAuditWarning(String message, ReservationId reservationId) {
        addAuditWarning(message + ": " + reservationId.value());
    }

    public void addAuditWarning(String message) {
        auditWarnings.add(message);
    }

    List<EventDispatcher.OutgoingEvent> outgoingEvents() {
        return List.copyOf(outgoingEvents);
    }

    RideStartedPlan planFor(RideStartedContext context) {
        return new RideStartedPlan(
                context.command().eventId(),
                context.now(),
                activeRideWrite,
                context.vehicleThatMustStayFree(),
                effects);
    }

    ApplyRideStarted.AppliedSummary summary() {
        return new ApplyRideStarted.AppliedSummary(
                activeRideWrite.isPresent(),
                convertedReservationId,
                compensatedReservationIds,
                expiredReservationIds,
                auditWarnings);
    }
}
