package com.urbanmove.rides.architecture.ports.out.zones;

import com.urbanmove.rides.architecture.model.ride.ZoneId;

/** Puerto de salida para validar la zona de destino contra el servicio `zones`. */
public interface ZonesCatalog {

    ZoneLookupResult checkZone(ZoneId zoneId);

    sealed interface ZoneLookupResult {

        record Exists() implements ZoneLookupResult {}

        record NotFound() implements ZoneLookupResult {}

        record Unavailable() implements ZoneLookupResult {}
    }
}
