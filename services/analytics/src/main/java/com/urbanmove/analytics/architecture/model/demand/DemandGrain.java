package com.urbanmove.analytics.architecture.model.demand;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Nivel de agregación de `dm_demand`. */
public enum DemandGrain {
    ZONE_HOUR_TYPE,
    ZONE_HOUR;

    public static ParseResult<DemandGrain> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: ZONE_HOUR_TYPE, ZONE_HOUR");
        }
        return switch (raw) {
            case "ZONE_HOUR_TYPE" -> new ParseResult.Valid<>(ZONE_HOUR_TYPE);
            case "ZONE_HOUR" -> new ParseResult.Valid<>(ZONE_HOUR);
            default -> new ParseResult.Invalid<>("must be one of: ZONE_HOUR_TYPE, ZONE_HOUR");
        };
    }
}
