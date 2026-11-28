package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.application.port.TelemetryReader;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.Objects;

/** Caso de uso: último estado conocido de un vehículo. */
public final class GetTelemetryUseCase {
    private final TelemetryReader reader;

    public GetTelemetryUseCase(TelemetryReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    public VehicleTelemetry execute(VehicleId id) {
        return reader.findById(id).orElseThrow(() -> new VehicleNotFoundException(id));
    }
}
