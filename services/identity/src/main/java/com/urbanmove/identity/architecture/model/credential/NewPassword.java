package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Contraseña en texto plano para registro o siembra (8 a 128 caracteres, sin recorte). */
public record NewPassword(String value) {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 128;

    public NewPassword {
        validate(value).orThrow("new password");
    }

    public static ParseResult<NewPassword> parse(String raw) {
        return validate(raw).map(NewPassword::new);
    }

    @Override
    public String toString() {
        return "NewPassword[REDACTED]";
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
