package com.urbanmove.history.application;

import java.util.Objects;

import com.urbanmove.history.application.port.HistoryEventReader;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;

/** Caso de uso: consultar eventos históricos globales con filtros. */
public final class ListHistoryEventsUseCase {
    private final HistoryEventReader reader;

    public ListHistoryEventsUseCase(HistoryEventReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    public HistoryPage execute(HistoryQuery query) {
        Objects.requireNonNull(query, "query");
        return reader.search(query);
    }
}
