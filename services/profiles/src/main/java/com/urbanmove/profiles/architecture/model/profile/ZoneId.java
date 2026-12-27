package com.urbanmove.profiles.architecture.model.profile;

import com.urbanmove.profiles.architecture.model.ParseResult;

import java.util.regex.Pattern;

/** Identificador de zona en formato slug propiedad del servicio zones. */
public record ZoneId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^[a-z0-9-]+$");

    public ZoneId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid zoneId: " + invalid.reason());
        }
    }

    public static ParseResult<ZoneId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new ZoneId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^[a-z0-9-]+$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
