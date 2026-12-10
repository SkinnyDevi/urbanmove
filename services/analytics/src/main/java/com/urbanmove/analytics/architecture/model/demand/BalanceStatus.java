package com.urbanmove.analytics.architecture.model.demand;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Estado de equilibrio entre disponibilidad y demanda en una franja horaria. */
public enum BalanceStatus {
    DEFICIT,
    BALANCED,
    SURPLUS;

    public static ParseResult<BalanceStatus> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: DEFICIT, BALANCED, SURPLUS");
        }
        return switch (raw) {
            case "DEFICIT" -> new ParseResult.Valid<>(DEFICIT);
            case "BALANCED" -> new ParseResult.Valid<>(BALANCED);
            case "SURPLUS" -> new ParseResult.Valid<>(SURPLUS);
            default -> new ParseResult.Invalid<>("must be one of: DEFICIT, BALANCED, SURPLUS");
        };
    }

    public static BalanceStatus fromValue(String raw) {
        return switch (parse(raw)) {
            case ParseResult.Valid<BalanceStatus> valid -> valid.value();
            case ParseResult.Invalid<BalanceStatus> invalid ->
                    throw new IllegalArgumentException("Invalid balanceStatus: " + invalid.reason());
        };
    }
}
