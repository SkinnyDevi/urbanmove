package com.urbanmove.relocationengine.architecture.model.common;

import com.urbanmove.relocationengine.architecture.model.ParseResult;

import java.util.Locale;

/** Official UrbanMove vehicle categories. */
public enum VehicleType {
    BIKE,
    SCOOTER;

    /** Parses a raw vehicle type string case-insensitively. */
    public static ParseResult<VehicleType> parse(String raw) {
        if (raw == null || raw.isBlank())
            return new ParseResult.Invalid<>("vehicleType must not be blank");
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BIKE" -> new ParseResult.Valid<>(BIKE);
            case "SCOOTER" -> new ParseResult.Valid<>(SCOOTER);
            default -> new ParseResult.Invalid<>("must be BIKE or SCOOTER");
        };
    }
}
