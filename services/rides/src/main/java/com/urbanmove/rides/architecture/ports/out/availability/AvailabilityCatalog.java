package com.urbanmove.rides.architecture.ports.out.availability;

import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;

/** Puerto de salida para consultar la disponibilidad de un vehículo (`GET /availability/vehicles/{id}`). */
public interface AvailabilityCatalog {

    VehicleCheckResult checkVehicle(VehicleId vehicleId);

    sealed interface VehicleCheckResult
            permits VehicleCheckResult.Usable,
                    VehicleCheckResult.NotAvailable,
                    VehicleCheckResult.NotFound,
                    VehicleCheckResult.Unavailable {

        /** El vehículo está `AVAILABLE` o `RESERVED` e incluye tipo y zona de origen. */
        record Usable(VehicleState state, VehicleType vehicleType, ZoneId zoneId)
                implements VehicleCheckResult {
        }

        record NotAvailable(VehicleState currentState) implements VehicleCheckResult {
        }

        record NotFound() implements VehicleCheckResult {
        }

        record Unavailable() implements VehicleCheckResult {
        }
    }
}
