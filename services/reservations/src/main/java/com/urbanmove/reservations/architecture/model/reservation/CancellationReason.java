package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.ParseResult;

/** Motivo de cancelación de una reserva (1..280 caracteres); el prefijo `SYSTEM_COMPENSATION:` es exclusivo del sistema. */
public record CancellationReason(String value) {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 280;
    public static final String SYSTEM_COMPENSATION_PREFIX = "SYSTEM_COMPENSATION:";

    public CancellationReason {
        switch (normalizeAndValidate(value)) {
            case ParseResult.Valid<String> valid -> value = valid.value();
            case ParseResult.Invalid<String> invalid ->
                    throw new IllegalArgumentException("Invalid cancellationReason: " + invalid.reason());
        }
    }

    public static ParseResult<CancellationReason> parse(String raw) {
        return switch (normalizeAndValidate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new CancellationReason(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    public static ParseResult<CancellationReason> parseUserReason(String raw) {
        return switch (normalizeAndValidate(raw)) {
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
            case ParseResult.Valid<String> valid -> {
                if (valid.value().startsWith(SYSTEM_COMPENSATION_PREFIX)) {
                    yield new ParseResult.Invalid<>(
                            "must not start with reserved prefix " + SYSTEM_COMPENSATION_PREFIX);
                }
                yield new ParseResult.Valid<>(new CancellationReason(valid.value()));
            }
        };
    }

    public static CancellationReason systemCompensationVehicleTaken(RideId rideId) {
        return new CancellationReason(
                SYSTEM_COMPENSATION_PREFIX + " vehicle taken by concurrent ride " + rideId.value());
    }

    public static CancellationReason systemCompensationAnotherVehicle(RideId rideId) {
        return new CancellationReason(
                SYSTEM_COMPENSATION_PREFIX + " user started ride " + rideId.value() + " on another vehicle");
    }

    public boolean isSystemCompensation() {
        return value.startsWith(SYSTEM_COMPENSATION_PREFIX);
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
