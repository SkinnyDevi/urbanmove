package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import java.util.Optional;

/** Comprueba en `availability` que el vehículo está `AVAILABLE` y en qué zona. */
final class VehicleCheck {

    private final AvailabilityCatalog availability;

    VehicleCheck(AvailabilityCatalog availability) {
        this.availability = availability;
    }

    Verdict check(VehicleId vehicleId) {
        return switch (availability.checkVehicle(vehicleId)) {
            case AvailabilityCatalog.VehicleCheckResult.Available(var type, var zoneId) -> new Passed(type, zoneId);
            case AvailabilityCatalog.VehicleCheckResult.NotFound _ ->
                    new Refused(new CreateReservation.Result.VehicleNotFound(vehicleId));
            case AvailabilityCatalog.VehicleCheckResult.Unavailable _ ->
                    new Refused(new CreateReservation.Result.DependencyUnavailable());
            case AvailabilityCatalog.VehicleCheckResult.NotAvailable(var state) ->
                    new Refused(new CreateReservation.Result.VehicleNotAvailable(vehicleId, Optional.of(state)));
        };
    }

    /** Resultado de la comprobación. */
    sealed interface Verdict {}

    /** Vehículo reservable, con su tipo y su zona. */
    record Passed(VehicleType vehicleType, ZoneId zoneId) implements Verdict {}

    /** La reserva no puede crearse. */
    record Refused(CreateReservation.Result result) implements Verdict {}
}
