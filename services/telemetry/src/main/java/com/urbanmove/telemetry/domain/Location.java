package com.urbanmove.telemetry.domain;

/** Posición GPS de un vehículo. */
public record Location(double lat, double lon) {
    public Location {
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            throw new IllegalArgumentException("location out of range");
        }
    }
}
