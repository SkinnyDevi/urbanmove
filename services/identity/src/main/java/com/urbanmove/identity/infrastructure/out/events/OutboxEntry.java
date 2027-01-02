package com.urbanmove.identity.infrastructure.out.events;

import java.util.Optional;
import java.util.UUID;

/** Evento guardado en el outbox y pendiente de publicar; {@code envelope} es el JSON que se envía tal cual. */
public record OutboxEntry(
        String pk, String eventId, String eventType, Optional<UUID> correlationId, String envelope) {}
