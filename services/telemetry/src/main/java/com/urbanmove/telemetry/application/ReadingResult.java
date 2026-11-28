package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.domain.VehicleId;
import java.time.Instant;

/** Resultado de una lectura del lote: el outcome del dominio o UNKNOWN_VEHICLE. */
public record ReadingResult(VehicleId vehicleId, Instant recordedAt, String outcome) {
    public static final String UNKNOWN_VEHICLE = "UNKNOWN_VEHICLE";
}
