package com.urbanmove.incidents.architecture.model.incident.handling;

import com.urbanmove.incidents.architecture.model.access.UserId;
import java.time.Instant;

/** Técnico que la atiende y cuándo empezó. */
public record Assigned(UserId technicianId, Instant startedAt) implements Handling {

    @Override
    public Instant lastChange(Instant reportedAt) {
        return startedAt;
    }
}
