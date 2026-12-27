package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Duration;
import java.time.Instant;

/** Regla R3a: convierte a `CONVERTED` un hold propio del usuario sobre `vehicleId` si cumple C1 y cota N1 (30 s). */
public final class OwnVehicleHoldConversionRule implements RideStartedRule {

    public static final Duration MAX_START_SKEW = RideStartedContext.OWN_HOLD_MAX_START_SKEW;

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        ApplyRideStarted.Command command = context.command();
        if (!(context.vehicleHold() instanceof VehicleHold.Active vh)
                || !vh.userId().equals(command.userId())) {
            return;
        }
        if (!(context.vehicleHoldReservation()
                instanceof Lookup.Found<Reservation>(Reservation.Active active))) {
            return;
        }
        if (context.isStaleForReservation(active)) {
            accumulator.addAuditWarning(
                    "Stale RideStarted ignored for reservation created after ride finished: "
                            + active.reservationId().value());
            return;
        }
        if (active.reservedAt().isAfter(command.startedAt().plus(MAX_START_SKEW))) {
            accumulator.addAuditWarning(
                    "Stale RideStarted ignored for own reservation created more than 30s after ride started: "
                            + active.reservationId().value());
            return;
        }
        // Asimetría deliberada M1c: convierte aunque holdExpiresAt <= now porque rides ya validó la reserva.
        Instant convertedAt =
                context.now().isBefore(active.reservedAt()) ? active.reservedAt() : context.now();
        if (active.convert(command.rideId(), convertedAt)
                instanceof TransitionResult.Transitioned<Reservation.Converted, Reservation.Action>(var converted)) {
            accumulator.addConversion(
                    new ReservationWriter.RideStartedEffect.ConvertReservation(converted, active.version()));
        }
    }
}
