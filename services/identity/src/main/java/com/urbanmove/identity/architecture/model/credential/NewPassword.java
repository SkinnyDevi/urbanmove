package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Contraseña en texto plano para registro o siembra (8 a 128 caracteres, sin recorte). */
public record NewPassword(String value) {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 128;

    public NewPassword {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid new password: " + invalid.reason());
        }
    }

    public static ParseResult<NewPassword> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new NewPassword(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    @Override
    public String toString() {
        return "NewPassword[REDACTED]";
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
