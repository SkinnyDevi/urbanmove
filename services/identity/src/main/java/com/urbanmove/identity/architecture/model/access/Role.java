package com.urbanmove.identity.architecture.model.access;

import com.urbanmove.identity.architecture.model.ParseResult;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Rol oficial de autorización dentro de UrbanMove. */
public enum Role {
    USER("user"),
    MAINTENANCE("maintenance"),
    ADMIN("admin");

    private static final String OFFICIAL_VALUES =
            Stream.of(values()).map(Role::value).collect(Collectors.joining(", "));

    private final String value;

    Role(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ParseResult<Role> parse(String raw) {
        return Stream.of(values())
                .filter(role -> role.value.equals(raw))
                .findFirst()
                .<ParseResult<Role>>map(ParseResult.Valid::new)
                .orElseGet(() -> new ParseResult.Invalid<>("must be one of: " + OFFICIAL_VALUES));
    }

    public static Role fromValue(String raw) {
        return parse(raw).orThrow("role");
    }
}
