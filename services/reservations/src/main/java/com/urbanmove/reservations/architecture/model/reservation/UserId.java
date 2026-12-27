package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador único de una cuenta de usuario (`usr-...`). */
public record UserId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^usr-[a-z0-9-]+$");

    public UserId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid userId: " + invalid.reason());
        }
    }

    public static ParseResult<UserId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new UserId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^usr-[a-z0-9-]+$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
