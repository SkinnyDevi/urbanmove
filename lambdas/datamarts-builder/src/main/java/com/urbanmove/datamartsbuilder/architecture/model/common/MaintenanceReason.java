package com.urbanmove.datamartsbuilder.architecture.model.common;

import java.util.Locale;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

/** Motivos oficiales de retirada de un vehículo a mantenimiento. */
public enum MaintenanceReason {
    LOW_BATTERY,
    BREAKDOWN,
    EXCESS_USAGE,
    INSPECTION,
    VANDALISM;

    public static ParseResult<MaintenanceReason> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("maintenanceReason must not be blank");
        }

        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "LOW_BATTERY" -> new ParseResult.Valid<>(LOW_BATTERY);
            case "BREAKDOWN" -> new ParseResult.Valid<>(BREAKDOWN);
            case "EXCESS_USAGE" -> new ParseResult.Valid<>(EXCESS_USAGE);
            case "INSPECTION" -> new ParseResult.Valid<>(INSPECTION);
            case "VANDALISM" -> new ParseResult.Valid<>(VANDALISM);
            default -> new ParseResult.Invalid<>(
                    "must be LOW_BATTERY, BREAKDOWN, EXCESS_USAGE, INSPECTION or VANDALISM");
        };
    }
}