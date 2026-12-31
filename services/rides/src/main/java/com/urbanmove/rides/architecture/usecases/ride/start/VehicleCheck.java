package com.urbanmove.rides.architecture.usecases.ride.start;

import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import java.util.Optional;

/** Comprueba en `availability` que el vehículo puede empezar un viaje y de qué zona sale. */
final class VehicleCheck {

    private final AvailabilityCatalog availability;

    VehicleCheck(AvailabilityCatalog availability) {
        this.availability = availability;
    }

    Verdict check(VehicleId vehicleId, boolean holdsReservation) {
        return switch (availability.checkVehicle(vehicleId)) {
            case AvailabilityCatalog.VehicleCheckResult.NotFound ignored ->
                    new Refused(new StartRide.Outcome.VehicleNotFound(vehicleId));
            case AvailabilityCatalog.VehicleCheckResult.Unavailable ignored ->
                    new Refused(new StartRide.Outcome.DependencyUnavailable("availability"));
            case AvailabilityCatalog.VehicleCheckResult.NotAvailable(var state) -> inState(vehicleId, state);
            case AvailabilityCatalog.VehicleCheckResult.Usable(var state, var type, var zoneId) ->
                    holdsReservation || state == VehicleState.AVAILABLE
                            ? new Passed(type, zoneId)
                            : inState(vehicleId, state);
        };
    }

    private static Verdict inState(VehicleId vehicleId, VehicleState state) {
        return new Refused(new StartRide.Outcome.VehicleNotAvailable(vehicleId, Optional.of(state)));
    }

    /** Resultado de la comprobación. */
    sealed interface Verdict {}

    /** Vehículo utilizable, con su tipo y su zona de origen. */
    record Passed(VehicleType vehicleType, ZoneId zoneId) implements Verdict {}

    /** El viaje no puede empezar. */
    record Refused(StartRide.Outcome outcome) implements Verdict {}
}
