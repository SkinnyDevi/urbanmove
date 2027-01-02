package com.urbanmove.reservations.architecture.model.reservation;

import com.urbanmove.reservations.architecture.model.IdFormat;
import com.urbanmove.reservations.architecture.model.ParseResult;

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
