package com.urbanmove.analytics.architecture.model.common;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Tipo de periodo de agregación analítica. */
public enum PeriodType {
    DAY,
    WEEK,
    MONTH,
    ALL;

    public static ParseResult<PeriodType> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: DAY, WEEK, MONTH, ALL");
        }
        return switch (raw) {
            case "DAY" -> new ParseResult.Valid<>(DAY);
            case "WEEK" -> new ParseResult.Valid<>(WEEK);
            case "MONTH" -> new ParseResult.Valid<>(MONTH);
            case "ALL" -> new ParseResult.Valid<>(ALL);
            default -> new ParseResult.Invalid<>("must be one of: DAY, WEEK, MONTH, ALL");
        };
    }

    public static PeriodType fromValue(String raw) {
        return switch (parse(raw)) {
            case ParseResult.Valid<PeriodType> valid -> valid.value();
            case ParseResult.Invalid<PeriodType> invalid ->
                    throw new IllegalArgumentException("Invalid periodType: " + invalid.reason());
        };
    }
}
