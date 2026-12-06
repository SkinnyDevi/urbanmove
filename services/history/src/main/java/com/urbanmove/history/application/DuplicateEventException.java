package com.urbanmove.history.application;

import java.util.UUID;

/** El evento ya había sido procesado por history (idempotencia transaccional). */
public final class DuplicateEventException extends RuntimeException {
    private final UUID eventId;

    public DuplicateEventException(UUID eventId) {
        super("Event already processed: " + eventId);
        this.eventId = eventId;
    }

    public UUID eventId() {
        return eventId;
    }
}
