package com.urbanmove.identity.infrastructure.logging;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/** Pone un correlationId en los logs del hilo mientras está abierto y al cerrarse restaura el anterior. */
public record CorrelationScope(Optional<String> previous) implements AutoCloseable {

    public static CorrelationScope open(UUID correlationId) {
        return open(Optional.of(correlationId));
    }

    /** Sin correlationId, los logs conservan el que ya tuviera el hilo. */
    public static CorrelationScope open(Optional<UUID> correlationId) {
        CorrelationScope scope = new CorrelationScope(Optional.ofNullable(MDC.get(JsonLogEncoder.CORRELATION_ID)));
        correlationId.ifPresent(id -> MDC.put(JsonLogEncoder.CORRELATION_ID, id.toString()));
        return scope;
    }

    @Override
    public void close() {
        previous.ifPresentOrElse(
                value -> MDC.put(JsonLogEncoder.CORRELATION_ID, value),
                () -> MDC.remove(JsonLogEncoder.CORRELATION_ID));
    }
}
