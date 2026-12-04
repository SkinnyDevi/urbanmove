package com.urbanmove.history.application.port;

import java.util.UUID;

/** Registro idempotente de eventos ya procesados. */
public interface ProcessedEvents {
    boolean isProcessed(UUID eventId);
}
