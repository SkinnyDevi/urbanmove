package com.urbanmove.history.application;


import java.time.Clock;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.urbanmove.history.application.port.HistoryEventWriter;
import com.urbanmove.history.application.port.ProcessedEvents;
import com.urbanmove.history.domain.HistoryEvent;

/** Caso de uso: proyectar un evento del bus en el historial de forma idempotente. */
public final class RecordHistoryEventUseCase {
    private static final Logger log = LoggerFactory.getLogger(RecordHistoryEventUseCase.class);

    private final HistoryEventWriter writer;
    private final ProcessedEvents processed;
    private final Clock clock;

    public RecordHistoryEventUseCase(HistoryEventWriter writer, ProcessedEvents processed, Clock clock) {
        this.writer = Objects.requireNonNull(writer);
        this.processed = Objects.requireNonNull(processed);
        this.clock = Objects.requireNonNull(clock);
    }

    public EventOutcome execute(IncomingHistoryEvent incoming) {
        Objects.requireNonNull(incoming, "incoming");
        if (processed.isProcessed(incoming.eventId())) 
            return duplicate(incoming);
        
        HistoryEvent event = new HistoryEvent(
                incoming.eventId(),
                incoming.timestamp(),
                incoming.source(),
                incoming.eventType(),
                incoming.schemaVersion(),
                incoming.correlationId(),
                incoming.vehicleId(),
                incoming.indexedVehicleIds(),
                incoming.userId(),
                incoming.zoneRef(),
                clock.instant(),
                incoming.payloadJson());

        try {
            writer.record(event);
        } catch (DuplicateEventException exception) {
            return duplicate(incoming);
        }
		
        log.atInfo()
                .addKeyValue("eventId", event.eventId().toString())
                .addKeyValue("eventType", event.eventType().name())
                .log("History event recorded");
        return EventOutcome.RECORDED;
    }

    private static EventOutcome duplicate(IncomingHistoryEvent incoming) {
        log.atInfo()
                .addKeyValue("eventId", incoming.eventId().toString())
                .addKeyValue("eventType", incoming.eventType().name())
                .log("Duplicate event ignored");
        return EventOutcome.DUPLICATE;
    }
}
