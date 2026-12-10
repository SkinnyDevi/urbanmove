package com.urbanmove.datamartsbuilder.architecture.model.common;

import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

import java.util.Locale;

/** Roles oficiales de usuario en el sistema (docs/contracts/asyncapi/schemas/common.schema.json). */
public enum UserRole {
    USER("user"),
    MAINTENANCE("maintenance"),
    ADMIN("admin");

    private final String wireValue;

    UserRole(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static ParseResult<UserRole> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("role must not be blank");
        }
		
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "user" -> new ParseResult.Valid<>(USER);
            case "maintenance" -> new ParseResult.Valid<>(MAINTENANCE);
            case "admin" -> new ParseResult.Valid<>(ADMIN);
            default -> new ParseResult.Invalid<>("must be user, maintenance or admin");
        };
    }
}
