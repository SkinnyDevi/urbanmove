package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador único de un viaje (`ride-...`). */
public record RideId(String value) {

    public static final int MAX_LENGTH = 64;
    private static final Pattern PATTERN = Pattern.compile("^ride-[a-z0-9-]+$");

    public RideId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid rideId: " + invalid.reason());
        }
    }

    public static ParseResult<RideId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new RideId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^ride-[a-z0-9-]+$");
        }
        if (raw.length() > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        return new ParseResult.Valid<>(raw);
    }
}
