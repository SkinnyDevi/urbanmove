package com.urbanmove.incidents.infrastructure.logging;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/** Pone un correlationId en los logs del hilo mientras está abierto y al cerrarse restaura el anterior. */
public record CorrelationScope(Optional<String> previous) implements AutoCloseable {

    public static final String CORRELATION_ID = "correlationId";

    public static CorrelationScope open(UUID correlationId) {
        CorrelationScope scope = new CorrelationScope(Optional.ofNullable(MDC.get(CORRELATION_ID)));
        MDC.put(CORRELATION_ID, correlationId.toString());
        return scope;
    }

    @Override
    public void close() {
        previous.ifPresentOrElse(value -> MDC.put(CORRELATION_ID, value), () -> MDC.remove(CORRELATION_ID));
    }
}
