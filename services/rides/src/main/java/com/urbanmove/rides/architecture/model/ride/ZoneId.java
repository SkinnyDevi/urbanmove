package com.urbanmove.rides.architecture.model.ride;

import com.urbanmove.rides.architecture.model.IdFormat;
import com.urbanmove.rides.architecture.model.ParseResult;

/** Identificador de zona urbana en formato slug (`^[a-z0-9-]+$`). */
public record ZoneId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^[a-z0-9-]+$");

    public ZoneId {
        FORMAT.validate(value).orThrow("zoneId");
    }

    public static ParseResult<ZoneId> parse(String raw) {
        return FORMAT.validate(raw).map(ZoneId::new);
    }
}
