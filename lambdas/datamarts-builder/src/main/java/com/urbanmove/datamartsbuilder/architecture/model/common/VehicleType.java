package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.util.Locale;

/** Tipos oficiales de vehículo en UrbanMove. */
public enum VehicleType {
    BIKE,
    SCOOTER;

    public static ParseResult<VehicleType> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("vehicleType must not be blank");
        }
		
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BIKE" -> new ParseResult.Valid<>(BIKE);
            case "SCOOTER" -> new ParseResult.Valid<>(SCOOTER);
            default -> new ParseResult.Invalid<>("must be BIKE or SCOOTER");
        };
    }
}
