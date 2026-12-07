package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Hash criptográfico persistido de una contraseña, oculto en `toString`. */
public record PasswordHash(String value) {

    public PasswordHash {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid password hash: " + invalid.reason());
        }
    }

    public static ParseResult<PasswordHash> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new PasswordHash(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    @Override
    public String toString() {
        return "PasswordHash[REDACTED]";
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        return new ParseResult.Valid<>(raw);
    }
}
