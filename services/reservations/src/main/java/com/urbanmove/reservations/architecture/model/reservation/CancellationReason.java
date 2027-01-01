package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.ParseResult;

/** Motivo de cancelación de una reserva (1..280 caracteres); el prefijo `SYSTEM_COMPENSATION:` es exclusivo del sistema. */
public record CancellationReason(String value) {

    public static final int MAX_LENGTH = 280;
    public static final String SYSTEM_COMPENSATION_PREFIX = "SYSTEM_COMPENSATION:";

    public CancellationReason {
        value = normalized(value).orThrow("cancellationReason");
    }

    public static ParseResult<CancellationReason> parse(String raw) {
        return normalized(raw).map(CancellationReason::new);
    }

    public static ParseResult<CancellationReason> parseUserReason(String raw) {
        ParseResult<CancellationReason> parsed = parse(raw);
        if (parsed instanceof ParseResult.Valid<CancellationReason>(var reason) && reason.isSystemCompensation()) {
            return new ParseResult.Invalid<>("must not start with reserved prefix " + SYSTEM_COMPENSATION_PREFIX);
        }
        return parsed;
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

    /** La longitud se mide antes de recortar los espacios. */
    private static ParseResult<String> normalized(String raw) {
        if (raw == null) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        if (raw.codePointCount(0, raw.length()) > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty()
                ? new ParseResult.Invalid<>("must not be blank")
                : new ParseResult.Valid<>(trimmed);
    }
}
