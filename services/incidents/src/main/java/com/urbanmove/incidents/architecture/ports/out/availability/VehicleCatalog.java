package com.urbanmove.incidents.architecture.ports.out.availability;

import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;

/** Puerto de consulta de vehículos en `availability`. */
public interface VehicleCatalog {

    VehicleLookup find(VehicleId vehicleId);

    /** Resultado de la consulta. */
    sealed interface VehicleLookup {

        /** Tipo del vehículo y zona donde está. */
        record Found(VehicleType type, ZoneId zoneId) implements VehicleLookup {
        }

        /** El vehículo no existe. */
        record NotFound() implements VehicleLookup {
        }

        /** `availability` no respondió. */
        record Unavailable() implements VehicleLookup {
        }
    }
}
