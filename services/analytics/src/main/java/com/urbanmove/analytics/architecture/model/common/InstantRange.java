package com.urbanmove.analytics.architecture.model.common;

import java.time.Instant;

/** Rango temporal UTC con invariante `start <= end` cuando ambos extremos están presentes. */
public record InstantRange(Instant start, Instant end) {

    public static final InstantRange UNBOUNDED = new InstantRange(null, null);

    public InstantRange {
        if (start != null && end != null && start.isAfter(end)) {
            throw new IllegalArgumentException("InstantRange start must not be after end");
        }
    }
}
