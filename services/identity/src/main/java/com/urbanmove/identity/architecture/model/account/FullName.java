package com.urbanmove.identity.architecture.model.account;

import com.urbanmove.identity.architecture.model.ParseResult;

/** Nombre completo del usuario normalizado (1 a 120 caracteres tras recorte). */
public record FullName(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 120;

    public FullName {
        value = normalizeAndValidate(value).orThrow("fullName");
    }

    public static ParseResult<FullName> parse(String raw) {
        return normalizeAndValidate(raw).map(FullName::new);
    }

    /** El máximo se comprueba antes de recortar: el contrato lo aplica al texto recibido. */
    private static ParseResult<String> normalizeAndValidate(String raw) {
        if (raw == null) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        if (raw.codePointCount(0, raw.length()) > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        String trimmed = raw.trim();
        if (trimmed.codePointCount(0, trimmed.length()) < MIN_LENGTH) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        return new ParseResult.Valid<>(trimmed);
    }
}
