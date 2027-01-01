package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;

/** Regla R3a: convierte a `CONVERTED` un hold propio del usuario sobre `vehicleId` si cumple C1 y cota N1 (30 s). */
public final class OwnVehicleHoldConversionRule implements RideStartedRule {

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan) {
        context.ownReservationOnVehicle().ifPresent(reservation -> convert(reservation, context, plan));
    }

    /** Asimetría deliberada M1c: convierte aunque haya vencido, porque `rides` ya validó la reserva. */
    private static void convert(
            ActiveReservation reservation, RideStartedContext context, RideStartedPlanAccumulator plan) {
        if (context.isStaleFor(reservation)) {
            plan.addAuditWarning(STALE_FOR_RESERVATION, reservation.reservationId());
            return;
        }
        if (context.reservedTooLateToConvert(reservation)) {
            plan.addAuditWarning(
                    "Stale RideStarted ignored for own reservation created more than 30s after ride started",
                    reservation.reservationId());
            return;
        }
        if (reservation.convert(context.command().rideId(), context.closingInstantOf(reservation))
                instanceof TransitionResult.Transitioned<ConvertedReservation, Reservation.Action>(var converted)) {
            plan.addConversion(new RideStartedEffect.ConvertReservation(converted, reservation.version()));
        }
    }
}
