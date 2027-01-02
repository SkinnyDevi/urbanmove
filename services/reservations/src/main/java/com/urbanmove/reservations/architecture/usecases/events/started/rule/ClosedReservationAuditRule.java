package com.urbanmove.reservations.architecture.usecases.events.started.rule;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedContext;
import com.urbanmove.reservations.architecture.usecases.events.started.RideStartedPlanAccumulator;
import java.util.Optional;

/** Regla R5: audita un `reservationId` ya cerrado sin inhibir R2, R3b ni R4 y sin escribir en DynamoDB. */
public final class ClosedReservationAuditRule implements RideStartedRule {

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator plan) {
        Optional<ReservationId> converted = context.reservationToConvert().map(ActiveReservation::reservationId);
        context.command()
                .reservationId()
                .filter(referencedId -> converted.filter(referencedId::equals).isEmpty())
                .ifPresent(referencedId -> warningAbout(context)
                        .ifPresent(warning -> plan.addAuditWarning(warning, referencedId)));
    }

    private static Optional<String> warningAbout(RideStartedContext context) {
        return switch (context.referencedReservation()) {
            case Lookup.Found<Reservation>(ExpiredReservation _) ->
                    Optional.of("RideStarted referenced a closed reservation (EXPIRED)");
            case Lookup.Found<Reservation>(CancelledReservation _) ->
                    Optional.of("RideStarted referenced a closed reservation (CANCELLED)");
            case Lookup.Found<Reservation>(ConvertedReservation converted)
                    when converted.rideId().equals(context.command().rideId()) -> Optional.empty();
            case Lookup.Found<Reservation>(ConvertedReservation _) ->
                    Optional.of("RideStarted referenced a reservation already converted to another ride");
            case Lookup.Found<Reservation>(ActiveReservation _) ->
                    Optional.of("RideStarted referenced an active reservation that was not converted");
            case Lookup.NotFound<Reservation> _ ->
                    Optional.of("RideStarted referenced an unknown reservation");
        };
    }
}
