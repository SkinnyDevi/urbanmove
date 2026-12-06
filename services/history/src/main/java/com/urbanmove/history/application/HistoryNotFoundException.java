package com.urbanmove.history.application;

/** El vehículo o usuario solicitado no tiene historial registrado. */
public final class HistoryNotFoundException extends RuntimeException {
    public HistoryNotFoundException(String message) {
        super(message);
    }
}
