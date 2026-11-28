package com.urbanmove.telemetrysim.domain;

/** Posición GPS; sabe desplazarse unos metros en una dirección. */
public record Location(double lat, double lon) {
    private static final double METERS_PER_DEGREE = 111_320;

    public Location {
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            throw new IllegalArgumentException("location out of range");
        }
    }

    public Location offset(double northMeters, double eastMeters) {
        double dLat = northMeters / METERS_PER_DEGREE;
        double dLon = eastMeters / (METERS_PER_DEGREE * Math.cos(Math.toRadians(lat)));
        return new Location(lat + dLat, lon + dLon);
    }

    public double metersTo(Location other) {
        double north = (other.lat - lat) * METERS_PER_DEGREE;
        double east = (other.lon - lon) * METERS_PER_DEGREE * Math.cos(Math.toRadians(lat));
        return Math.hypot(north, east);
    }
}
