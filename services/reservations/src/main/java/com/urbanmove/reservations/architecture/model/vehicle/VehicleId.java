package com.urbanmove.reservations.architecture.model.vehicle;

import com.urbanmove.reservations.architecture.model.IdFormat;
import com.urbanmove.reservations.architecture.model.ParseResult;

/** Identificador único de un vehículo de la flota (`veh-...`). */
public record VehicleId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^veh-[a-z0-9-]+$");

    public VehicleId {
        FORMAT.validate(value).orThrow("vehicleId");
    }

    public static ParseResult<VehicleId> parse(String raw) {
        return FORMAT.validate(raw).map(VehicleId::new);
    }
}
