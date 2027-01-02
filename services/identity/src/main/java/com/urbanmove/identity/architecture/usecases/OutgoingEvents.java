package com.urbanmove.identity.architecture.usecases;

import com.urbanmove.identity.architecture.model.account.lifecycle.DomainEvent;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Envuelve los eventos de dominio con sus identificadores de trazabilidad. */
public final class OutgoingEvents {

    private OutgoingEvents() {
    }

    public static List<EventDispatcher.OutgoingEvent> wrap(
            List<DomainEvent> events, UUID correlationId, Supplier<UUID> eventIds) {
        return events.stream()
                .map(event -> new EventDispatcher.OutgoingEvent(eventIds.get(), correlationId, event))
                .toList();
    }
}
