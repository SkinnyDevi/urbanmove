package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.IdFormat;
import com.urbanmove.rides.architecture.model.ParseResult;

/** Identificador único de una reserva (`res-...`). */
public record ReservationId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^res-[a-z0-9-]+$");

    public ReservationId {
        FORMAT.validate(value).orThrow("reservationId");
    }

    public static ParseResult<ReservationId> parse(String raw) {
        return FORMAT.validate(raw).map(ReservationId::new);
    }
}
