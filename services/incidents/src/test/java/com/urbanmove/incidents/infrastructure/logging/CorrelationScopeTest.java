package com.urbanmove.incidents.infrastructure.logging;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** El correlationId del hilo dura lo que su ámbito. */
class CorrelationScopeTest {

    @AfterEach
    void clearLogContext() {
        MDC.clear();
    }

    @Test
    void theValueIsRemovedIfThereWasNone() {
        try (CorrelationScope ignored = CorrelationScope.open(CORRELATION_ID)) {
            assertEquals(CORRELATION_ID.toString(), MDC.get("correlationId"));
        }
        assertNull(MDC.get("correlationId"));
    }

    @Test
    void nestedScopesRestoreThePreviousValueAndNothingElse() {
        MDC.put("other", "kept");
        UUID outer = UUID.randomUUID();
        try (CorrelationScope ignored = CorrelationScope.open(outer)) {
            CorrelationScope.open(CORRELATION_ID).close();
            assertEquals(outer.toString(), MDC.get("correlationId"));
        }
        assertEquals("kept", MDC.get("other"));
    }
}
