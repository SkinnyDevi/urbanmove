package com.urbanmove.history.application.port;

import com.urbanmove.history.domain.HistoryEvent;

/** Escritura transaccional de eventos proyectados en history. */
public interface HistoryEventWriter {
    void record(HistoryEvent event);
}
