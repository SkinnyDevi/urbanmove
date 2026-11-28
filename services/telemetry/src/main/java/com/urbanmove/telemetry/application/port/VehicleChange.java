package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.Objects;

/** Un vehículo modificado, con la versión que tenía al leerlo (null si es nuevo). */
public record VehicleChange(VehicleTelemetry vehicle, Long expectedVersion) {
    public VehicleChange {
        Objects.requireNonNull(vehicle, "vehicle");
    }

    public static VehicleChange created(VehicleTelemetry vehicle) {
        return new VehicleChange(vehicle, null);
    }

    public static VehicleChange updated(VehicleTelemetry vehicle) {
        return new VehicleChange(vehicle, vehicle.version());
    }
}
