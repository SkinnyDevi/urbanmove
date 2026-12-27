package com.urbanmove.profiles.architecture.model.profile;

import com.urbanmove.profiles.architecture.model.ParseResult;

/** Tipo de vehículo preferido por el usuario. */
public enum VehicleType {
    BIKE,
    SCOOTER;

    public static ParseResult<VehicleType> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: BIKE, SCOOTER");
        }
        return switch (raw) {
            case "BIKE" -> new ParseResult.Valid<>(BIKE);
            case "SCOOTER" -> new ParseResult.Valid<>(SCOOTER);
            default -> new ParseResult.Invalid<>("must be one of: BIKE, SCOOTER");
        };
    }

    public static VehicleType fromValue(String raw) {
        return switch (parse(raw)) {
            case ParseResult.Valid<VehicleType> valid -> valid.value();
            case ParseResult.Invalid<VehicleType> invalid ->
                    throw new IllegalArgumentException("Invalid vehicleType: " + invalid.reason());
        };
    }
}
