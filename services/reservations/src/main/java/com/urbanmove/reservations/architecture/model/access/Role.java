package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.ParseResult;

/** Rol oficial de autorización dentro de UrbanMove. */
public enum Role {
    USER,
    MAINTENANCE,
    ADMIN;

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
}
