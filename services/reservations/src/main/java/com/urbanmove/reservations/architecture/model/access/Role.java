package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.ParseResult;

/** Rol oficial de autorización dentro de UrbanMove. */
public enum Role {
    USER("user"),
    MAINTENANCE("maintenance"),
    ADMIN("admin");

    private final String value;

    Role(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ParseResult<Role> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must be one of: user, maintenance, admin");
        }
        return switch (raw) {
            case "user" -> new ParseResult.Valid<>(USER);
            case "maintenance" -> new ParseResult.Valid<>(MAINTENANCE);
            case "admin" -> new ParseResult.Valid<>(ADMIN);
            default -> new ParseResult.Invalid<>("must be one of: user, maintenance, admin");
        };
    }

    public static Role fromValue(String raw) {
        return switch (parse(raw)) {
            case ParseResult.Valid<Role> valid -> valid.value();
            case ParseResult.Invalid<Role> invalid ->
                    throw new IllegalArgumentException("Invalid role: " + invalid.reason());
        };
    }
}
