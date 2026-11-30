package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Null Object ZoneRef y validación de ZoneId en la capa de dominio. */
class ZoneRefTest {

    @ParameterizedTest
    @ValueSource(strings = {"tafira", "mesa-y-lopez", "las-canteras", "zone-1"})
    void acceptsValidZoneSlugs(String slug) {
        ZoneId zoneId = new ZoneId(slug);

        assertTrue(zoneId.isPresent());
        assertEquals(slug, zoneId.value());
        assertEquals(slug, zoneId.asNullableValue());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "Tafira", "mesa y lopez", "las_canteras", "zone/1"})
    void rejectsInvalidZoneSlugs(String invalid) {
        assertThrows(IllegalArgumentException.class, () -> new ZoneId(invalid));
    }

    @Test
    void noneRepresentsAbsentZoneWithoutNullPointers() {
        ZoneRef none = ZoneRef.NONE;

        assertFalse(none.isPresent());
        assertNull(none.asNullableValue());
    }

    @Test
    void sealedHierarchyExhaustivelySwitchesBetweenPresentAndAbsent() {
        ZoneRef present = new ZoneId("triana");
        ZoneRef absent = ZoneRef.NONE;

        assertEquals("triana", describe(present));
        assertEquals("none", describe(absent));
    }

    private static String describe(ZoneRef ref) {
        return switch (ref) {
            case ZoneId id -> id.value();
            case ZoneRef.None ignored -> "none";
        };
    }
}
