package com.urbanmove.reservations.architecture.ports.out.availability;

import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;

/** Puerto de salida de solo lectura para verificar la disponibilidad operativa de un vehículo en `availability`. */
public interface AvailabilityCatalog {

    VehicleCheckResult checkVehicle(VehicleId vehicleId);

    /** Resultado sellado de consultar el estado operativo del vehículo en `availability`. */
    sealed interface VehicleCheckResult
            permits VehicleCheckResult.Available,
                    VehicleCheckResult.NotAvailable,
                    VehicleCheckResult.NotFound,
                    VehicleCheckResult.Unavailable {

        record Available(VehicleType vehicleType, ZoneId zoneId) implements VehicleCheckResult {
        }

        record NotAvailable(VehicleState currentState) implements VehicleCheckResult {
        }

        record NotFound() implements VehicleCheckResult {
        }

        record Unavailable() implements VehicleCheckResult {
        }
    }
}
