package com.urbanmove.history.infrastructure.events;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Objects;
import java.util.Optional;

import com.urbanmove.history.application.IncomingHistoryEvent;

/** Traduce el JSON de un evento del bus al modelo de history. */
public final class EventTranslator {
    private final ObjectMapper json;

    public EventTranslator(ObjectMapper json) {
        this.json = Objects.requireNonNull(json);
    }

    public static final class MalformedEventException extends RuntimeException {
        public MalformedEventException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public Optional<IncomingHistoryEvent> translate(String body) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
