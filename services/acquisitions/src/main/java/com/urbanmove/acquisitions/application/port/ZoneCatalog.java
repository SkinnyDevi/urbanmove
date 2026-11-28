package com.urbanmove.acquisitions.application.port;

import com.urbanmove.acquisitions.domain.ZoneId;

/** Puerto hacia el catálogo de zones; lanza ZonesUnavailableException si no responde. */
public interface ZoneCatalog {
    boolean exists(ZoneId zone, String bearer, String correlationId);
}
