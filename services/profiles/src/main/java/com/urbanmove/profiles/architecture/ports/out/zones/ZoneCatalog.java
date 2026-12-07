package com.urbanmove.profiles.architecture.ports.out.zones;

import com.urbanmove.profiles.architecture.model.profile.ZoneId;

/** Puerto de salida para comprobar la existencia de una zona en el servicio zones. */
public interface ZoneCatalog {

    ZoneCheckResult checkExists(ZoneId zoneId);

    /** Resultado de consultar la existencia de una zona. */
    enum ZoneCheckResult {
        EXISTS,
        NOT_FOUND,
        UNAVAILABLE
    }
}
