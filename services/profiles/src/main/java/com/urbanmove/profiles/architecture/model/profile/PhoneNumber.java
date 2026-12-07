package com.urbanmove.profiles.architecture.model.profile;

import com.urbanmove.profiles.architecture.model.ParseResult;

import java.util.regex.Pattern;

/** Teléfono de contacto opcional del usuario según el contrato OpenAPI. */
public record PhoneNumber(String value) {

    private static final Pattern PATTERN = Pattern.compile("^\\+?[0-9 -]{6,20}$");

    public PhoneNumber {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid phone: " + invalid.reason());
        }
    }

    public static ParseResult<PhoneNumber> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new PhoneNumber(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || raw.isBlank() || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must be a valid phone number");
        }
        return new ParseResult.Valid<>(raw);
    }
}
