package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;

/** Regla R5: audita un `reservationId` ya cerrado sin inhibir R2, R3b ni R4 y sin escribir en DynamoDB. */
public final class ClosedReservationAuditRule implements RideStartedRule {

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        context.command().reservationId().ifPresent(referencedId -> evaluateReferenced(referencedId, context, accumulator));
    }

    private static void evaluateReferenced(
            ReservationId referencedId, RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        if (context.ownVehicleHoldConvertedReservationId().map(referencedId::equals).orElse(false)) {
            return;
        }
        switch (context.referencedReservation()) {
            case Lookup.Found<Reservation>(Reservation.Expired ignored) ->
                    accumulator.addAuditWarning(
                            "RideStarted referenced a closed reservation (EXPIRED): " + referencedId.value());
            case Lookup.Found<Reservation>(Reservation.Cancelled ignored) ->
                    accumulator.addAuditWarning(
                            "RideStarted referenced a closed reservation (CANCELLED): " + referencedId.value());
            case Lookup.Found<Reservation>(Reservation.Converted converted) -> {
                if (!converted.rideId().equals(context.command().rideId())) {
                    accumulator.addAuditWarning(
                            "RideStarted referenced a reservation already converted to another ride: "
                                    + referencedId.value());
                }
            }
            case Lookup.Found<Reservation>(Reservation.Active ignored) -> {
                // Reserva aún activa pero no elegible para R3a (p. ej. vehículo distinto o evento obsoleto).
                accumulator.addAuditWarning(
                        "RideStarted referenced an active reservation that was not converted: "
                                + referencedId.value());
            }
            case Lookup.NotFound<Reservation> ignored ->
                    accumulator.addAuditWarning(
                            "RideStarted referenced an unknown reservation: " + referencedId.value());
        }
    }
}
