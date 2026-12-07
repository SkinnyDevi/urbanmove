package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Contraseña en texto plano para inicio de sesión (1 a 128 caracteres, sin recorte). */
public record RawPassword(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 128;

    public RawPassword {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid password: " + invalid.reason());
        }
    }

    public static ParseResult<RawPassword> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new RawPassword(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    @Override
    public String toString() {
        return "RawPassword[REDACTED]";
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null) {
            return new ParseResult.Invalid<>(
                    "must be between " + MIN_LENGTH + " and " + MAX_LENGTH + " characters");
        }
        int length = raw.codePointCount(0, raw.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            return new ParseResult.Invalid<>(
                    "must be between " + MIN_LENGTH + " and " + MAX_LENGTH + " characters");
        }
        return new ParseResult.Valid<>(raw);
    }
}
