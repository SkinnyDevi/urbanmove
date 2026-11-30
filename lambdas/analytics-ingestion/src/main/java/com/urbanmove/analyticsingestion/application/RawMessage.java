package com.urbanmove.analyticsingestion.application;

import java.util.Objects;

/** Mensaje entrante de SQS antes de validar o parsear el evento. */
public record RawMessage(String messageId, String body) {
    public RawMessage {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(body, "body");
    }
}
