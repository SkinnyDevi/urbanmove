package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.domain.ZoneId;

/** La zona inicial no está en el catálogo de zones. */
public final class UnknownZoneException extends RuntimeException {
    public UnknownZoneException(ZoneId zone) {
        super("Unknown zone: " + zone.value());
    }
}
