package com.urbanmove.datamartsbuilder.architecture.model.common;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;

/** Dimensiones temporales derivadas en UTC para ventanas horarias y franjas de demanda/viajes. */
public record TimeSlot(
        String eventDate,
        Instant hourStart,
        Instant hourEnd,
        String timeSlotLabel,
        String periodWeek,
        String periodMonth,
        String dayOfWeek) {

    public TimeSlot {
        requireText(eventDate, "eventDate");
        if (hourStart == null) {
            throw new IllegalArgumentException("hourStart must not be null");
        }

        if (hourEnd == null || !hourEnd.isAfter(hourStart)) {
            throw new IllegalArgumentException("hourEnd must be strictly after hourStart");
        }

        requireText(timeSlotLabel, "timeSlotLabel");
        requireText(periodWeek, "periodWeek");
        requireText(periodMonth, "periodMonth");
        requireText(dayOfWeek, "dayOfWeek");
    }

    public static TimeSlot from(Instant instant) {
        if (instant == null) {
            throw new IllegalArgumentException("instant must not be null");
        }
		
        ZonedDateTime utc = instant.atZone(ZoneOffset.UTC);
        int year = utc.getYear();
        int month = utc.getMonthValue();
        int day = utc.getDayOfMonth();
        int hour = utc.getHour();

        String eventDate = String.format("%04d-%02d-%02d", year, month, day);
        Instant hourStart = utc.truncatedTo(ChronoUnit.HOURS).toInstant();
        Instant hourEnd = hourStart.plus(1, ChronoUnit.HOURS);
        String slotLabel = slotLabelForHour(hour);
        String periodWeek = String.format(
                "%04d-W%02d",
                utc.get(IsoFields.WEEK_BASED_YEAR),
                utc.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        String periodMonth = String.format("%04d-%02d", year, month);
        String dayOfWeek = utc.getDayOfWeek().name();

        return new TimeSlot(eventDate, hourStart, hourEnd, slotLabel, periodWeek, periodMonth, dayOfWeek);
    }

    private static String slotLabelForHour(int hour) {
        if (hour < 6) {
            return "00-06";
        }
        if (hour < 10) {
            return "06-10";
        }
        if (hour < 14) {
            return "10-14";
        }
        if (hour < 18) {
            return "14-18";
        }
        if (hour < 22) {
            return "18-22";
        }
        return "22-24";
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
