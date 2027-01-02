package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Contraseña en texto plano para inicio de sesión (1 a 128 caracteres, sin recorte). */
public record RawPassword(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 128;

    public RawPassword {
        validate(value).orThrow("password");
    }

    public static ParseResult<RawPassword> parse(String raw) {
        return validate(raw).map(RawPassword::new);
    }

    @Override
    public String toString() {
        return "RawPassword[REDACTED]";
    }

    private static ParseResult<String> validate(String raw) {
        int length = raw == null ? 0 : raw.codePointCount(0, raw.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            return new ParseResult.Invalid<>(
                    "must be between " + MIN_LENGTH + " and " + MAX_LENGTH + " characters");
        }
        return new ParseResult.Valid<>(raw);
    }
}
