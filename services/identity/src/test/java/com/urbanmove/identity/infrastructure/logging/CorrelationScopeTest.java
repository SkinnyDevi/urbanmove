package com.urbanmove.identity.infrastructure.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

final class CorrelationScopeTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void restoresThePreviousCorrelationWhenClosed() {
        UUID inner = UUID.randomUUID();
        MDC.put(JsonLogEncoder.CORRELATION_ID, "outer");

        try (CorrelationScope _ = CorrelationScope.open(inner)) {
            assertEquals(inner.toString(), MDC.get(JsonLogEncoder.CORRELATION_ID));
        }

        assertEquals("outer", MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void keepsTheCurrentCorrelationWhenThereIsNoNewOne() {
        MDC.put(JsonLogEncoder.CORRELATION_ID, "outer");

        try (CorrelationScope _ = CorrelationScope.open(Optional.empty())) {
            assertEquals("outer", MDC.get(JsonLogEncoder.CORRELATION_ID));
        }

        assertEquals("outer", MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void leavesNoCorrelationWhenThereWasNone() {
        try (CorrelationScope _ = CorrelationScope.open(UUID.randomUUID())) {
            // Solo importa lo que queda al cerrar.
        }

        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }
}
