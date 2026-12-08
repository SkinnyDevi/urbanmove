package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Acumulador mutable de los efectos tipados y avisos de auditoría producidos por las reglas `RideStartedRule`. */
public final class RideStartedPlanAccumulator {

    private Optional<ReservationWriter.ActiveRideWrite> activeRideWrite = Optional.empty();
    private Optional<ReservationId> convertedReservationId = Optional.empty();
    private final List<ReservationId> compensatedReservationIds = new ArrayList<>();
    private final List<ReservationId> expiredReservationIds = new ArrayList<>();
    private final List<ReservationWriter.RideStartedEffect> effects = new ArrayList<>();
    private final List<EventDispatcher.OutgoingEvent> outgoingEvents = new ArrayList<>();
    private final List<String> auditWarnings = new ArrayList<>();

    public void writeActiveRideMarker(ReservationWriter.ActiveRideWrite write) {
        this.activeRideWrite = Optional.of(write);
    }

    public void addConversion(ReservationWriter.RideStartedEffect.ConvertReservation effect) {
        effects.add(effect);
        convertedReservationId = Optional.of(effect.converted().reservationId());
    }

    public void addCompensation(ReservationWriter.RideStartedEffect.CompensateReservation effect) {
        effects.add(effect);
        outgoingEvents.add(effect.event());
        compensatedReservationIds.add(effect.cancelled().reservationId());
    }

    public void addExpiration(ReservationWriter.RideStartedEffect.ExpireReservation effect) {
        effects.add(effect);
        outgoingEvents.add(effect.event());
        expiredReservationIds.add(effect.expired().reservationId());
    }

    public void addAuditWarning(String message) {
        auditWarnings.add(message);
    }

    public boolean hasOwnVehicleHoldConversion() {
        return convertedReservationId.isPresent();
    }

    public Optional<ReservationId> convertedReservationId() {
        return convertedReservationId;
    }

    public List<EventDispatcher.OutgoingEvent> outgoingEvents() {
        return List.copyOf(outgoingEvents);
    }

    public ReservationWriter.RideStartedPlan buildPlan(
            UUID eventId, Instant processedAt, Optional<VehicleId> guardVehicleHoldAbsent) {
        return new ReservationWriter.RideStartedPlan(
                eventId, processedAt, activeRideWrite, guardVehicleHoldAbsent, effects);
    }

    public ApplyRideStarted.AppliedSummary buildSummary() {
        return new ApplyRideStarted.AppliedSummary(
                activeRideWrite.isPresent(),
                convertedReservationId,
                compensatedReservationIds,
                expiredReservationIds,
                auditWarnings);
    }
}
