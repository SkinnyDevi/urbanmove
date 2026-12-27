package com.urbanmove.relocationengine.architecture.model.common;

import com.urbanmove.relocationengine.architecture.model.ParseResult;

import java.util.Locale;

/** Relocation decision strategies supported by the contract (AGENTS.md §5.4). */
public enum RelocationStrategyType {
    THRESHOLD_RULE,
    PREDICTIVE_MODEL;

    /** Parses a raw relocation strategy string case-insensitively. */
    public static ParseResult<RelocationStrategyType> parse(String raw) {
        if (raw == null || raw.isBlank())
            return new ParseResult.Invalid<>("strategy must not be blank");
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "THRESHOLD_RULE" -> new ParseResult.Valid<>(THRESHOLD_RULE);
            case "PREDICTIVE_MODEL" -> new ParseResult.Valid<>(PREDICTIVE_MODEL);
            default -> new ParseResult.Invalid<>("must be THRESHOLD_RULE or PREDICTIVE_MODEL");
        };
    }
}
