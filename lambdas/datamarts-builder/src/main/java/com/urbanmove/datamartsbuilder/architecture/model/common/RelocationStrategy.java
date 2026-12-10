package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.util.Locale;

/** Estrategia de decisión del motor de recolocación (AGENTS.md §5.4). */
public enum RelocationStrategy {
    THRESHOLD_RULE,
    PREDICTIVE_MODEL;

    public static ParseResult<RelocationStrategy> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("strategy must not be blank");
        }
		
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "THRESHOLD_RULE" -> new ParseResult.Valid<>(THRESHOLD_RULE);
            case "PREDICTIVE_MODEL" -> new ParseResult.Valid<>(PREDICTIVE_MODEL);
            default -> new ParseResult.Invalid<>("must be THRESHOLD_RULE or PREDICTIVE_MODEL");
        };
    }
}
