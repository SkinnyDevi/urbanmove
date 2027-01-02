package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.IdFormat;
import com.urbanmove.reservations.architecture.model.ParseResult;

/** Identificador único de un viaje (`ride-...`, 64 caracteres como máximo). */
public record RideId(String value) {

    public static final int MAX_LENGTH = 64;

    private static final IdFormat FORMAT = new IdFormat("^ride-[a-z0-9-]+$");

    public RideId {
        validate(value).orThrow("rideId");
    }

    public static ParseResult<RideId> parse(String raw) {
        return validate(raw).map(RideId::new);
    }

    private static ParseResult<String> validate(String raw) {
        ParseResult<String> format = FORMAT.validate(raw);
        if (format instanceof ParseResult.Valid<String>(var id) && id.length() > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        return format;
    }
}
