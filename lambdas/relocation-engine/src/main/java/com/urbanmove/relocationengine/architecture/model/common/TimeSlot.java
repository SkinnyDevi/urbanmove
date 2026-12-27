package com.urbanmove.relocationengine.architecture.model.common;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Half-open UTC evaluation interval where {@code end} is strictly after {@code start}. */
public record TimeSlot(Instant start, Instant end) {

    public TimeSlot {
        if (start == null)
            throw new IllegalArgumentException("start must not be null");
        if (end == null || !end.isAfter(start))
            throw new IllegalArgumentException("end must be strictly after start");
    }

    /** Creates a one-hour UTC window starting at the given instant. */
    public static TimeSlot hourlyWindow(Instant hourStart) {
        if (hourStart == null)
            throw new IllegalArgumentException("hourStart must not be null");
        return new TimeSlot(hourStart, hourStart.plus(1, ChronoUnit.HOURS));
    }
}
