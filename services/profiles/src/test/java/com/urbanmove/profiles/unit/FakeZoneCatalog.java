package com.urbanmove.profiles.unit;

import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.out.zones.ZoneCatalog;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Doble configurable de ZoneCatalog con contador de invocaciones para los tests unitarios. */
final class FakeZoneCatalog implements ZoneCatalog {

    private final Set<ZoneId> knownZones = new HashSet<>();
    private final AtomicInteger invocations = new AtomicInteger();
    private boolean unavailable;

    FakeZoneCatalog withZones(String... zoneIds) {
        for (String zoneId : zoneIds) {
            knownZones.add(new ZoneId(zoneId));
        }
        return this;
    }

    FakeZoneCatalog setUnavailable(boolean unavailable) {
        this.unavailable = unavailable;
        return this;
    }

    @Override
    public ZoneCheckResult checkExists(ZoneId zoneId) {
        invocations.incrementAndGet();
        if (unavailable) {
            return ZoneCheckResult.UNAVAILABLE;
        }
        if (knownZones.contains(zoneId)) {
            return ZoneCheckResult.EXISTS;
        }
        return ZoneCheckResult.NOT_FOUND;
    }

    int invocations() {
        return invocations.get();
    }
}
