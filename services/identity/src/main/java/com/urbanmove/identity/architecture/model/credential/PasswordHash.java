package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Hash criptográfico persistido de una contraseña, oculto en `toString`. */
public record PasswordHash(String value) {

    public PasswordHash {
        validate(value).orThrow("password hash");
    }

    public static ParseResult<PasswordHash> parse(String raw) {
        return validate(raw).map(PasswordHash::new);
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
