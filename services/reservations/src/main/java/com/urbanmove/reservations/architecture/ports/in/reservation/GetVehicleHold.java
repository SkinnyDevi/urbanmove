package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.time.Instant;
import java.util.Optional;

/** Puerto de entrada: consulta consistente del apartado activo de un vehículo sin exponer datos ajenos. */
public interface GetVehicleHold {

    Result execute(Command command);

    /** Orden de consulta del apartado activo de un vehículo. */
    record Command(Caller caller, VehicleId vehicleId) {
    }

    /** Proyección visible del apartado del vehículo según el rol y pertenencia del invocador. */
    record HoldView(
            VehicleId vehicleId,
            boolean held,
            boolean heldByRequester,
            Optional<ReservationId> reservationId,
            Optional<Instant> expiresAt) {
    }

    /** Resultado sellado de la consulta del apartado de un vehículo. */
    sealed interface Result permits Result.Found, Result.Forbidden {

        record Found(HoldView view) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
