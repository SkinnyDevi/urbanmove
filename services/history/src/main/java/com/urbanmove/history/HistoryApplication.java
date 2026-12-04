package com.urbanmove.history;

import com.urbanmove.history.infrastructure.ServiceConfig;

/** Punto de entrada y composición del servicio history. */
public final class HistoryApplication implements AutoCloseable {
    private HistoryApplication() {
    }

    public static HistoryApplication start(ServiceConfig config) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    public int port() {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @Override
    public void close() {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
