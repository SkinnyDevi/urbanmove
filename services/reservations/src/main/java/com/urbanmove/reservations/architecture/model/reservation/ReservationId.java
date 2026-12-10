package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador único de una reserva (`res-...`). */
public record ReservationId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^res-[a-z0-9-]+$");

    public ReservationId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid reservationId: " + invalid.reason());
        }
    }

    public static ParseResult<ReservationId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new ReservationId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^res-[a-z0-9-]+$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
