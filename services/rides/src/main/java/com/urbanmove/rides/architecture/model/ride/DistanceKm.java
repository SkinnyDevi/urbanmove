package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.ParseResult;
import java.math.BigDecimal;

/** Distancia aproximada recorrida en un viaje, en kilómetros (>= 0). */
public record DistanceKm(BigDecimal value) {

    public DistanceKm {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException("distanceKm must be >= 0");
        }
    }

    public static ParseResult<DistanceKm> parse(BigDecimal raw) {
        if (raw == null || raw.signum() < 0) {
            return new ParseResult.Invalid<>("must be a number >= 0");
        }
        return new ParseResult.Valid<>(new DistanceKm(raw));
    }
}
