package com.urbanmove.history.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.urbanmove.history.application.port.HistoryQuery;

/** Auditoría de los invariantes de dominio y Value Objects de history. */
class DomainValueObjectsTest {

    @ParameterizedTest
    @ValueSource(strings = {"veh-0001", "veh-it-abc123", "veh-a"})
    void vehicleIdAcceptsValidIds(String valid) {
        assertEquals(valid, new VehicleId(valid).value());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "VEH-001", "0001", "veh_1", "veh-"})
    void vehicleIdRejectsInvalidIds(String invalid) {
        assertThrows(RuntimeException.class, () -> new VehicleId(invalid));
    }

    @ParameterizedTest
    @ValueSource(strings = {"usr-0001", "usr-test-01", "usr-a"})
    void userIdAcceptsValidIds(String valid) {
        assertEquals(valid, new UserId(valid).value());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "USR-1", "user-1", "usr_1", "usr-"})
    void userIdRejectsInvalidIds(String invalid) {
        assertThrows(RuntimeException.class, () -> new UserId(invalid));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tafira", "mesa-y-lopez", "las-canteras"})
    void zoneIdAcceptsValidSlugsAndImplementsZoneRef(String valid) {
        ZoneId zone = new ZoneId(valid);
        assertEquals(valid, zone.value());
        assertTrue(zone.isPresent());
        assertEquals(valid, zone.asNullableValue());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "Tafira", "zona 1", "zona_1"})
    void zoneIdRejectsInvalidSlugs(String invalid) {
        assertThrows(RuntimeException.class, () -> new ZoneId(invalid));
    }

    @Test
    void zoneRefNoneImplementsNullObjectSafely() {
        assertFalse(ZoneRef.NONE.isPresent());
        assertNull(ZoneRef.NONE.asNullableValue());
        assertSame(ZoneRef.NONE, ZoneRef.ofNullable(null));
        assertSame(ZoneRef.NONE, ZoneRef.ofNullable("   "));
        assertEquals(new ZoneId("tafira"), ZoneRef.ofNullable("tafira"));
        assertThrows(IllegalArgumentException.class, () -> ZoneRef.ofNullable("INVALID!"));
    }

    @Test
    void historyEventTypeMatchesExactlyTheTwelveSubscribedEvents() {
        assertEquals(12, HistoryEventType.values().length);
        for (HistoryEventType type : HistoryEventType.values()) {
            assertEquals(java.util.Optional.of(type), HistoryEventType.fromName(type.name()));
        }
        assertTrue(HistoryEventType.fromName("UserRegistered").isEmpty());
        assertTrue(HistoryEventType.fromName("DemandHotspotDetected").isEmpty());
        assertTrue(HistoryEventType.fromName(null).isEmpty());
        assertTrue(HistoryEventType.fromName("UnknownEvent").isEmpty());
    }

    @Test
    void historyQueryEnforcesLimitAndTimeBounds() {
        Instant t1 = Instant.parse("2026-11-15T10:00:00Z");
        Instant t2 = Instant.parse("2026-11-15T11:00:00Z");

        assertDoesNotThrow(() -> HistoryQuery.forTimeline(null, t1, t1, 1, null));
        assertDoesNotThrow(() -> HistoryQuery.forTimeline(null, t1, t2, HistoryQuery.MAX_LIMIT, null));

        assertThrows(IllegalArgumentException.class, () -> HistoryQuery.forTimeline(null, null, null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> HistoryQuery.forTimeline(null, null, null, 201, null));
        assertThrows(IllegalArgumentException.class, () -> HistoryQuery.forTimeline(null, t2, t1, 50, null));
    }
}
