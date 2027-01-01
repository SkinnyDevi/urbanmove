package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Regla R4: compensa o expira un hold propio del usuario en otro vehículo `V1` (si no aplicó R3a, cota N2/P3 5 s). */
public final class OtherVehicleUserHoldCompensationRule implements RideStartedRule {

    public static final Duration MAX_CLOCK_SKEW = Duration.ofSeconds(5);

    private final HoldRelease holdRelease;

    public OtherVehicleUserHoldCompensationRule(Supplier<UUID> eventIds) {
        this.holdRelease = new HoldRelease(Objects.requireNonNull(eventIds, "eventIds"));
    }

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan) {
        if (context.reservationToConvert().isEmpty()) {
            context.ownReservationOnAnotherVehicle().ifPresent(reservation -> release(reservation, context, plan));
        }
    }

    private void release(
            ActiveReservation reservation, RideStartedContext context, RideStartedPlanAccumulator plan) {
        if (context.isStaleFor(reservation)) {
            plan.addAuditWarning(STALE_FOR_RESERVATION, reservation.reservationId());
            return;
        }
        if (reservation.reservedAt().isAfter(context.command().startedAt().plus(MAX_CLOCK_SKEW))) {
            plan.addAuditWarning(
                    "RideStarted ignored for user hold on another vehicle created more than 5s after ride started",
                    reservation.reservationId());
            return;
        }
        var reason = CancellationReason.systemCompensationAnotherVehicle(context.command().rideId());
        holdRelease.release(reservation, reason, context, plan);
    }
}
