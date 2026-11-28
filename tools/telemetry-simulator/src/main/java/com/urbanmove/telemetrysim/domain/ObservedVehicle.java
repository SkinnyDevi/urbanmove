package com.urbanmove.telemetrysim.domain;

import java.time.Instant;
import java.util.Objects;

/** Lo que telemetry sabe ahora de un vehículo: de aquí retoma y sigue el simulador. */
public record ObservedVehicle(String vehicleId, String zoneId, Integer batteryLevel, Location location,
                              double odometerKm, Instant lastReadingAt, Instant lastServiceAt) {
    public ObservedVehicle {
        Objects.requireNonNull(vehicleId);
        Objects.requireNonNull(zoneId);
    }

    public boolean servicedAfterLastReading() {
        return lastServiceAt != null && (lastReadingAt == null || lastServiceAt.isAfter(lastReadingAt));
    }
}
