package com.urbanmove.telemetrysim.domain;

import java.util.Objects;
import java.util.random.RandomGenerator;

/** Zona de la ciudad como un círculo: centro y radio. */
public record ZoneArea(String zoneId, Location center, double radiusMeters) {
    public ZoneArea {
        Objects.requireNonNull(zoneId);
        Objects.requireNonNull(center);
        if (radiusMeters <= 0) {
            throw new IllegalArgumentException("radiusMeters must be positive");
        }
    }

    public Location randomPoint(RandomGenerator random) {
        double distance = radiusMeters * Math.sqrt(random.nextDouble());
        double angle = random.nextDouble() * 2 * Math.PI;
        return center.offset(distance * Math.cos(angle), distance * Math.sin(angle));
    }

    public boolean contains(Location location) {
        return center.metersTo(location) <= radiusMeters;
    }
}
