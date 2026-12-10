package com.urbanmove.analytics.architecture.model.common;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Estrategia de generación de órdenes de recolocación. */
public enum RelocationStrategy {
    THRESHOLD_RULE,
    PREDICTIVE_MODEL;

    public static ParseResult<RelocationStrategy> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: THRESHOLD_RULE, PREDICTIVE_MODEL");
        }
        return switch (raw) {
            case "THRESHOLD_RULE" -> new ParseResult.Valid<>(THRESHOLD_RULE);
            case "PREDICTIVE_MODEL" -> new ParseResult.Valid<>(PREDICTIVE_MODEL);
            default -> new ParseResult.Invalid<>("must be one of: THRESHOLD_RULE, PREDICTIVE_MODEL");
        };
    }

    public static RelocationStrategy fromValue(String raw) {
        return switch (parse(raw)) {
            case ParseResult.Valid<RelocationStrategy> valid -> valid.value();
            case ParseResult.Invalid<RelocationStrategy> invalid ->
                    throw new IllegalArgumentException("Invalid relocationStrategy: " + invalid.reason());
        };
    }
}
