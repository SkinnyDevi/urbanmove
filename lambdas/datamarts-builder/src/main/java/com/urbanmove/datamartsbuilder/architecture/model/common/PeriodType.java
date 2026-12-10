package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.util.Locale;

/** Granularidad temporal admitida en los Data Marts periódicos. */
public enum PeriodType {
    DAY,
    WEEK,
    MONTH,
    ALL;

    public static ParseResult<PeriodType> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("periodType must not be blank");
        }
		
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "DAY" -> new ParseResult.Valid<>(DAY);
            case "WEEK" -> new ParseResult.Valid<>(WEEK);
            case "MONTH" -> new ParseResult.Valid<>(MONTH);
            case "ALL" -> new ParseResult.Valid<>(ALL);
            default -> new ParseResult.Invalid<>("must be one of DAY, WEEK, MONTH, ALL");
        };
    }
}
