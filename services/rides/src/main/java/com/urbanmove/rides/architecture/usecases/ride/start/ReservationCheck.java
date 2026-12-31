package com.urbanmove.rides.architecture.usecases.ride.start;

import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import java.util.Optional;

/** Comprueba la reserva indicada o, sin ella, el apartado vigente del vehículo. */
final class ReservationCheck {

    private final ReservationsCatalog reservations;

    ReservationCheck(ReservationsCatalog reservations) {
        this.reservations = reservations;
    }

    Verdict check(UserId userId, VehicleId vehicleId, Optional<ReservationId> requested) {
        return requested
                .map(reservationId -> named(userId, vehicleId, reservationId))
                .orElseGet(() -> held(vehicleId));
    }

    private Verdict named(UserId userId, VehicleId vehicleId, ReservationId requestedId) {
        return switch (reservations.getReservation(requestedId)) {
            case ReservationsCatalog.ReservationLookupResult.NotFound ignored ->
                    new Refused(new StartRide.Outcome.ReservationNotFound(requestedId));
            case ReservationsCatalog.ReservationLookupResult.Forbidden ignored ->
                    new Refused(new StartRide.Outcome.ReservationForbidden(requestedId));
            case ReservationsCatalog.ReservationLookupResult.Unavailable ignored ->
                    new Refused(new StartRide.Outcome.DependencyUnavailable("reservations"));
            case ReservationsCatalog.ReservationLookupResult.Found found ->
                    usable(userId, vehicleId, requestedId, found);
        };
    }

    private static Verdict usable(
            UserId userId,
            VehicleId vehicleId,
            ReservationId requestedId,
            ReservationsCatalog.ReservationLookupResult.Found found) {
        if (!found.userId().equals(userId)) {
            return new Refused(new StartRide.Outcome.ReservationForbidden(requestedId));
        }
        if (!"ACTIVE".equals(found.status())) {
            return new Refused(new StartRide.Outcome.ReservationNotActive(requestedId, found.status()));
        }
        if (!found.vehicleId().equals(vehicleId)) {
            return new Refused(new StartRide.Outcome.ReservationVehicleMismatch(requestedId, vehicleId));
        }
        return new Passed(Optional.of(found.reservationId()));
    }

    private Verdict held(VehicleId vehicleId) {
        return switch (reservations.getVehicleHold(vehicleId)) {
            case ReservationsCatalog.VehicleHoldLookupResult.Unavailable ignored ->
                    new Refused(new StartRide.Outcome.DependencyUnavailable("reservations"));
            case ReservationsCatalog.VehicleHoldLookupResult.HeldByAnother ignored -> new Refused(
                    new StartRide.Outcome.VehicleNotAvailable(vehicleId, Optional.of(VehicleState.RESERVED)));
            case ReservationsCatalog.VehicleHoldLookupResult.HeldByRequester(var ownReservationId) ->
                    new Passed(Optional.of(ownReservationId));
            case ReservationsCatalog.VehicleHoldLookupResult.Free ignored -> new Passed(Optional.empty());
        };
    }

    /** Resultado de la comprobación. */
    sealed interface Verdict {}

    /** Se puede seguir; la reserva va vacía si el vehículo estaba libre. */
    record Passed(Optional<ReservationId> reservationId) implements Verdict {}

    /** El viaje no puede empezar. */
    record Refused(StartRide.Outcome outcome) implements Verdict {}
}
