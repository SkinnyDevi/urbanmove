package com.urbanmove.analytics.architecture.model.common;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Identificador de periodo analítico (`YYYY-MM-DD`, `YYYY-Www`, `YYYY-MM` o `ALL`). */
public record PeriodId(String value) {

    public static final PeriodId ALL = new PeriodId("ALL");

    public PeriodId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid period: " + invalid.reason());
        }
    }

    public static ParseResult<PeriodId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new PeriodId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || raw.isBlank() || raw.length() < 3) {
            return new ParseResult.Invalid<>("must be a non-blank string with length >= 3");
        }
        return new ParseResult.Valid<>(raw);
    }
}
