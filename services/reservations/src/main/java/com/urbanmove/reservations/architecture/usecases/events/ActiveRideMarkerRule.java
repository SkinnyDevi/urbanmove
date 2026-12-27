package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Duration;
import java.time.Instant;

/** Regla R2: registra el marcador de viaje activo `VEHICLE#<vehicleId>#RIDE` (TTL defensivo `startedAt + 24 h`). */
public final class ActiveRideMarkerRule implements RideStartedRule {

    public static final Duration MARKER_TTL = Duration.ofHours(24);

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        if (context.hasNewerActiveRide()) {
            accumulator.addAuditWarning(
                    "Stale RideStarted ignored: a newer active ride marker already exists for "
                            + context.command().vehicleId().value());
            return;
        }
        if (!context.includeActiveRideMarker()) {
            return;
        }
        if (context.endedRide() instanceof Lookup.Found<?>) {
            return;
        }
        ApplyRideStarted.Command command = context.command();
        Instant markerExpiresAt = command.startedAt().plus(MARKER_TTL);
        if (!markerExpiresAt.isAfter(context.now())) {
            // N5: TTL defensivo calculado desde startedAt ya venció; no se escribe un marcador caducado.
            return;
        }
        accumulator.writeActiveRideMarker(new ReservationWriter.ActiveRideWrite(
                command.vehicleId(),
                command.rideId(),
                command.userId(),
                command.startedAt(),
                markerExpiresAt));
    }
}
