package com.urbanmove.analyticsingestion.domain;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.Objects;

/** Dimensiones temporales derivadas en UTC para enriquecimiento en curated/. */
public record TimeSlot(
        String eventDate,
        String hourStart,
        String timeSlotLabel,
        String periodWeek,
        String periodMonth,
        String dayOfWeek) {

    public TimeSlot {
        requireText(eventDate, "eventDate");
        requireText(hourStart, "hourStart");
        requireText(timeSlotLabel, "timeSlotLabel");
        requireText(periodWeek, "periodWeek");
        requireText(periodMonth, "periodMonth");
        requireText(dayOfWeek, "dayOfWeek");
    }

    public static TimeSlot from(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        ZonedDateTime utc = instant.atZone(ZoneOffset.UTC);
        int year = utc.getYear();
        int month = utc.getMonthValue();
        int day = utc.getDayOfMonth();
        int hour = utc.getHour();

        String eventDate = String.format("%04d-%02d-%02d", year, month, day);
        String hourStart = String.format("%sT%02d:00:00.000Z", eventDate, hour);
        String slotLabel = slotLabelForHour(hour);
        String periodWeek = String.format("%04d-W%02d",
                utc.get(IsoFields.WEEK_BASED_YEAR), utc.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        String periodMonth = String.format("%04d-%02d", year, month);
        String dayOfWeek = utc.getDayOfWeek().name();

        return new TimeSlot(eventDate, hourStart, slotLabel, periodWeek, periodMonth, dayOfWeek);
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
