package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;
import java.time.Duration;
import java.time.Instant;

/** Regla R2: registra el marcador de viaje activo `VEHICLE#<vehicleId>#RIDE` (TTL defensivo `startedAt + 24 h`). */
public final class ActiveRideMarkerRule implements RideStartedRule {

    public static final Duration MARKER_TTL = Duration.ofHours(24);

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan) {
        ApplyRideStarted.Command command = context.command();
        if (context.hasNewerActiveRide()) {
            plan.addAuditWarning("Stale RideStarted ignored: a newer active ride marker already exists for "
                    + command.vehicleId().value());
            return;
        }
        Instant markerExpiresAt = command.startedAt().plus(MARKER_TTL);
        // N5: con un evento muy atrasado el marcador nacería ya caducado.
        boolean alreadyExpired = !markerExpiresAt.isAfter(context.now());
        if (context.markers().writable() && !context.markers().rideEnded() && !alreadyExpired) {
            plan.writeActiveRideMarker(new RideStartedPlan.ActiveRideWrite(
                    command.vehicleId(), command.rideId(), command.userId(), command.startedAt(), markerExpiresAt));
        }
    }
}
