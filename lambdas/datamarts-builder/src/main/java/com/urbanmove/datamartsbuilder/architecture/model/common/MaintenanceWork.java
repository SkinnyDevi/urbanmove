package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.util.Locale;

/** Trabajos oficiales realizados durante una orden de mantenimiento. */
public enum MaintenanceWork {
    RECHARGE,
    REPAIR,
    INSPECTION;

    public static ParseResult<MaintenanceWork> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("maintenanceWork must not be blank");
        }
		
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "RECHARGE" -> new ParseResult.Valid<>(RECHARGE);
            case "REPAIR" -> new ParseResult.Valid<>(REPAIR);
            case "INSPECTION" -> new ParseResult.Valid<>(INSPECTION);
            default -> new ParseResult.Invalid<>("must be RECHARGE, REPAIR or INSPECTION");
        };
    }
}
