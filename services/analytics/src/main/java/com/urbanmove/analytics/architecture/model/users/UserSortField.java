package com.urbanmove.analytics.architecture.model.users;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Criterio de ordenación para el ranking de usuarios de `dm_users`. */
public enum UserSortField {
    RIDES_COUNT("ridesCount"),
    CANCELLATIONS_COUNT("cancellationsCount"),
    EXPIRATIONS_COUNT("expirationsCount"),
    TOTAL_SPEND_EUR("totalSpendEur");

    private final String value;

    UserSortField(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ParseResult<UserSortField> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>(
                    "must be one of: ridesCount, cancellationsCount, expirationsCount, totalSpendEur");
        }
        return switch (raw) {
            case "ridesCount" -> new ParseResult.Valid<>(RIDES_COUNT);
            case "cancellationsCount" -> new ParseResult.Valid<>(CANCELLATIONS_COUNT);
            case "expirationsCount" -> new ParseResult.Valid<>(EXPIRATIONS_COUNT);
            case "totalSpendEur" -> new ParseResult.Valid<>(TOTAL_SPEND_EUR);
            default -> new ParseResult.Invalid<>(
                    "must be one of: ridesCount, cancellationsCount, expirationsCount, totalSpendEur");
        };
    }
}
