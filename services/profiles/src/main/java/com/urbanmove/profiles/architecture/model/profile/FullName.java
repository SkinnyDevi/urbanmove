package com.urbanmove.profiles.architecture.model.profile;

import com.urbanmove.profiles.architecture.model.ParseResult;

/** Nombre completo del usuario normalizado (1 a 120 puntos de código Unicode). */
public record FullName(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 120;

    public FullName {
        switch (normalizeAndValidate(value)) {
            case ParseResult.Valid<String> valid -> value = valid.value();
            case ParseResult.Invalid<String> invalid ->
                    throw new IllegalArgumentException("Invalid fullName: " + invalid.reason());
        }
    }

    public static ParseResult<FullName> parse(String raw) {
        return switch (normalizeAndValidate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new FullName(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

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
