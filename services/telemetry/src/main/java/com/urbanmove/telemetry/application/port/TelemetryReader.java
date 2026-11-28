package com.urbanmove.telemetry.application.port;

import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.Optional;

/** Puerto de lectura de la telemetría de un vehículo. */
public interface TelemetryReader {
    Optional<VehicleTelemetry> findById(VehicleId id);
}
