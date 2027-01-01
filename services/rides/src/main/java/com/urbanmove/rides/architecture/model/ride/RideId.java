package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.IdFormat;
import com.urbanmove.rides.architecture.model.ParseResult;

/** Identificador único de un viaje (`ride-...`). */
public record RideId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^ride-[a-z0-9-]+$");

    public RideId {
        FORMAT.validate(value).orThrow("rideId");
    }

    public static ParseResult<RideId> parse(String raw) {
        return FORMAT.validate(raw).map(RideId::new);
    }
}
