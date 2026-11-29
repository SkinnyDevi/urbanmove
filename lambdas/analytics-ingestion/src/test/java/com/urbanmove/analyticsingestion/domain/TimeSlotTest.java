package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Cálculo determinista en UTC de ventanas horarias, franjas y periodos ISO. */
class TimeSlotTest {

    static Stream<Arguments> slotBoundaries() {
        return Stream.of(
                Arguments.of("2026-11-15T00:00:00.000Z", "00-06", "2026-11-15T00:00:00.000Z"),
                Arguments.of("2026-11-15T05:59:59.999Z", "00-06", "2026-11-15T05:00:00.000Z"),
                Arguments.of("2026-11-15T06:00:00.000Z", "06-10", "2026-11-15T06:00:00.000Z"),
                Arguments.of("2026-11-15T09:59:59.999Z", "06-10", "2026-11-15T09:00:00.000Z"),
                Arguments.of("2026-11-15T10:00:00.000Z", "10-14", "2026-11-15T10:00:00.000Z"),
                Arguments.of("2026-11-15T13:59:59.999Z", "10-14", "2026-11-15T13:00:00.000Z"),
                Arguments.of("2026-11-15T14:00:00.000Z", "14-18", "2026-11-15T14:00:00.000Z"),
                Arguments.of("2026-11-15T17:59:59.999Z", "14-18", "2026-11-15T17:00:00.000Z"),
                Arguments.of("2026-11-15T18:00:00.000Z", "18-22", "2026-11-15T18:00:00.000Z"),
                Arguments.of("2026-11-15T21:59:59.999Z", "18-22", "2026-11-15T21:00:00.000Z"),
                Arguments.of("2026-11-15T22:00:00.000Z", "22-24", "2026-11-15T22:00:00.000Z"),
                Arguments.of("2026-11-15T23:59:59.999Z", "22-24", "2026-11-15T23:00:00.000Z")
        );
    }

    @ParameterizedTest
    @MethodSource("slotBoundaries")
    void assignsCorrectTimeSlotLabelAndHourStartAcrossAllSixBands(
            String isoTimestamp, String expectedSlot, String expectedHourStart) {
        TimeSlot slot = TimeSlot.from(Instant.parse(isoTimestamp));

        assertEquals(expectedSlot, slot.timeSlotLabel());
        assertEquals(expectedHourStart, slot.hourStart());
    }

    @Test
    void derivesUtcDateMonthWeekAndDayOfWeek() {
        TimeSlot sunday = TimeSlot.from(Instant.parse("2026-11-15T09:27:30.000Z"));
        assertEquals("2026-11-15", sunday.eventDate());
        assertEquals("2026-11-15T09:00:00.000Z", sunday.hourStart());
        assertEquals("06-10", sunday.timeSlotLabel());
        assertEquals("2026-W46", sunday.periodWeek());
        assertEquals("2026-11", sunday.periodMonth());
        assertEquals("SUNDAY", sunday.dayOfWeek());

        TimeSlot monday = TimeSlot.from(Instant.parse("2026-11-16T08:00:00.000Z"));
        assertEquals("2026-W47", monday.periodWeek());
        assertEquals("MONDAY", monday.dayOfWeek());
    }

    @Test
    void handlesIsoWeekBasedYearBoundaryAcrossNewYear() {
        TimeSlot dec31 = TimeSlot.from(Instant.parse("2026-12-31T23:30:00.000Z"));
        TimeSlot jan01 = TimeSlot.from(Instant.parse("2027-01-01T00:00:00.000Z"));

        assertEquals("2026-W53", dec31.periodWeek());
        assertEquals("THURSDAY", dec31.dayOfWeek());
        assertEquals("2026-W53", jan01.periodWeek());
        assertEquals("2027-01", jan01.periodMonth());
        assertEquals("FRIDAY", jan01.dayOfWeek());
    }
}
