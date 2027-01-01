package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.IdFormat;
import com.urbanmove.reservations.architecture.model.ParseResult;

/** Identificador de servicio para tokens técnicos (`svc-...`). */
public record ServiceId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^svc-[a-z0-9-]+$");

    public ServiceId {
        FORMAT.validate(value).orThrow("serviceId");
    }

    public static ParseResult<ServiceId> parse(String raw) {
        return FORMAT.validate(raw).map(ServiceId::new);
    }
}
