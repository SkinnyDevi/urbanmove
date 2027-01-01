package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Regla R3b: compensa (`SYSTEM_COMPENSATION`) o expira un hold ajeno en `vehicleId` según solape real (carrera 5A). */
public final class OtherUserVehicleHoldCompensationRule implements RideStartedRule {

    private final HoldRelease holdRelease;

    public OtherUserVehicleHoldCompensationRule(Supplier<UUID> eventIds) {
        this.holdRelease = new HoldRelease(Objects.requireNonNull(eventIds, "eventIds"));
    }

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan) {
        context.othersReservationOnVehicle().ifPresent(reservation -> release(reservation, context, plan));
    }

    private void release(
            ActiveReservation reservation, RideStartedContext context, RideStartedPlanAccumulator plan) {
        if (context.isStaleFor(reservation)) {
            plan.addAuditWarning(STALE_FOR_RESERVATION, reservation.reservationId());
            return;
        }
        var reason = CancellationReason.systemCompensationVehicleTaken(context.command().rideId());
        holdRelease.release(reservation, reason, context, plan);
    }
}
