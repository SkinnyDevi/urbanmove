package com.urbanmove.history.application;

import java.util.Objects;

import com.urbanmove.history.application.port.HistoryEventReader;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.UserId;

/** Caso de uso: historial de reservas y viajes de un usuario. */
public final class GetUserHistoryUseCase {
    private final HistoryEventReader reader;

    public GetUserHistoryUseCase(HistoryEventReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    public HistoryPage execute(UserId userId, HistoryQuery query) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
