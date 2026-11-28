package com.urbanmove.telemetrysim.domain;

import java.time.Instant;
import java.util.Objects;

/** Lectura que el vehículo envía a telemetry. */
public record Reading(String vehicleId, Instant recordedAt, int batteryLevel, Location location, double odometerKm) {
    public Reading {
        Objects.requireNonNull(vehicleId);
        Objects.requireNonNull(recordedAt);
        Objects.requireNonNull(location);
    }
}
