package com.urbanmove.reservations.architecture.ports.out.events;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import java.util.List;
import java.util.UUID;

/** Puerto de salida para despachar eventos de dominio tras su persistencia en el outbox. */
public interface EventDispatcher {

    void dispatch(List<OutgoingEvent> events);

    /** Despacho best-effort con timeout corto para el barrido; el relé del outbox garantiza la entrega. */
    default void dispatchBestEffort(List<OutgoingEvent> events) {
        dispatch(events);
    }

    /** Evento de dominio listo para su publicación con identificadores de trazabilidad. */
    record OutgoingEvent(UUID eventId, UUID correlationId, DomainEvent event) {}
}
