package com.urbanmove.telemetry.domain;

import java.time.Instant;
import java.util.Objects;

/** Una lectura de telemetría enviada por el vehículo. */
public record Reading(VehicleId vehicleId, Instant recordedAt, int batteryLevel, Location location, double odometerKm) {
    public Reading {
        Objects.requireNonNull(vehicleId, "vehicleId");
        Objects.requireNonNull(recordedAt, "recordedAt");
        Objects.requireNonNull(location, "location");
        if (batteryLevel < 0 || batteryLevel > 100) {
            throw new IllegalArgumentException("batteryLevel must be between 0 and 100");
        }
        if (odometerKm < 0 || Double.isNaN(odometerKm) || Double.isInfinite(odometerKm)) {
            throw new IllegalArgumentException("odometerKm must be a positive number");
        }
    }
}
