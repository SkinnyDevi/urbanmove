package com.urbanmove.history.application;

import java.time.Clock;
import java.util.Objects;

import com.urbanmove.history.application.port.HistoryEventWriter;
import com.urbanmove.history.application.port.ProcessedEvents;

/** Caso de uso: proyectar un evento del bus en el historial de forma idempotente. */
public final class RecordHistoryEventUseCase {
    private final HistoryEventWriter writer;
    private final ProcessedEvents processed;
    private final Clock clock;

    public RecordHistoryEventUseCase(HistoryEventWriter writer, ProcessedEvents processed, Clock clock) {
        this.writer = Objects.requireNonNull(writer);
        this.processed = Objects.requireNonNull(processed);
        this.clock = Objects.requireNonNull(clock);
    }

    public EventOutcome execute(IncomingHistoryEvent incoming) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
