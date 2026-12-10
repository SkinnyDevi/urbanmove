package com.urbanmove.rides.architecture.model.vehicle;

import com.urbanmove.rides.architecture.model.ParseResult;

/** Tipo de vehículo de movilidad urbana (`BIKE` o `SCOOTER`). */
public enum VehicleType {
    BIKE,
    SCOOTER;

    public static ParseResult<VehicleType> parse(String raw) {
        if (raw == null) {
            return new ParseResult.Invalid<>("must be one of: BIKE, SCOOTER");
        }
        return switch (raw) {
            case "BIKE" -> new ParseResult.Valid<>(BIKE);
            case "SCOOTER" -> new ParseResult.Valid<>(SCOOTER);
            default -> new ParseResult.Invalid<>("must be one of: BIKE, SCOOTER");
        };
    }
}
