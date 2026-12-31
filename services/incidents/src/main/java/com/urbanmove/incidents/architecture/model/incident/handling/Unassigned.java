package com.urbanmove.incidents.architecture.model.incident.handling;

import java.time.Instant;

/** Ningún técnico ha empezado a atenderla. */
public record Unassigned() implements Handling {

    @Override
    public Instant lastChange(Instant reportedAt) {
        return reportedAt;
    }
}
