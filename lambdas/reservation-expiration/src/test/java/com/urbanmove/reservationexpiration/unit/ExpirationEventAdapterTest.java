package com.urbanmove.reservationexpiration.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationRunSummary;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep.Result;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep.StopReason;
import com.urbanmove.reservationexpiration.infrastructure.in.lambda.ExpirationEventAdapter;
import com.urbanmove.reservationexpiration.infrastructure.in.lambda.ExpirationSweepFailedException;
import com.urbanmove.reservationexpiration.infrastructure.logging.JsonLogEncoder;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Pruebas unitarias de ExpirationEventAdapter: correlación, MDC, respuestas y excepción de fallo. */
final class ExpirationEventAdapterTest {

    private static final UUID CORRELATION_ID = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

    @Test
    void setsAndCleansMdcCorrelationIdOnCompletedRun() {
        AtomicReference<String> observedMdc = new AtomicReference<>();
        RunExpirationSweep stub = cmd -> {
            observedMdc.set(MDC.get(JsonLogEncoder.CORRELATION_ID));
            return new Result.Completed(new ExpirationRunSummary(cmd.batchCorrelationId(), 3, 1, false, 1));
        };
        ExpirationEventAdapter adapter = new ExpirationEventAdapter(stub, 50, () -> CORRELATION_ID);

        Map<String, Object> response = adapter.handle(new ScheduledEvent(), null);

        assertEquals(CORRELATION_ID.toString(), observedMdc.get());
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
        assertEquals("COMPLETED", response.get("status"));
        assertEquals(CORRELATION_ID.toString(), response.get("batchCorrelationId"));
        assertEquals(3, response.get("expiredCount"));
        assertEquals(1, response.get("batchesProcessed"));
        assertEquals(false, response.get("hasMore"));
        assertEquals(1, response.get("attempts"));
    }

    @Test
    void returnsSuccessMapOnStoppedEarlyWithoutThrowing() {
        RunExpirationSweep stub = cmd -> new Result.StoppedEarly(
                new ExpirationRunSummary(cmd.batchCorrelationId(), 50, 1, true, 1),
                StopReason.SAFETY_MARGIN_REACHED);
        ExpirationEventAdapter adapter = new ExpirationEventAdapter(stub, 50, () -> CORRELATION_ID);

        Map<String, Object> response = adapter.handle(new ScheduledEvent(), null);

        assertEquals("STOPPED_EARLY", response.get("status"));
        assertEquals("SAFETY_MARGIN_REACHED", response.get("stopReason"));
        assertEquals(true, response.get("hasMore"));
        assertEquals(50, response.get("expiredCount"));
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void throwsExpirationSweepFailedExceptionAndCleansMdcOnFailure() {
        RunExpirationSweep stub = cmd -> new Result.Failed(
                cmd.batchCorrelationId(), 10, 1, 4, "HTTP 503", null);
        ExpirationEventAdapter adapter = new ExpirationEventAdapter(stub, 50, () -> CORRELATION_ID);

        ExpirationSweepFailedException ex = assertThrows(
                ExpirationSweepFailedException.class,
                () -> adapter.handle(new ScheduledEvent(), null));

        assertEquals(CORRELATION_ID, ex.batchCorrelationId());
        assertEquals(10, ex.totalExpired());
        assertEquals(1, ex.batchesProcessed());
        assertEquals(4, ex.totalAttempts());
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));
    }

    @Test
    void validatesConstructorArguments() {
        RunExpirationSweep stub = cmd -> new Result.Completed(
                new ExpirationRunSummary(cmd.batchCorrelationId(), 0, 1, false, 1));
        assertThrows(NullPointerException.class, () -> new ExpirationEventAdapter(null, 50));
        assertThrows(NullPointerException.class, () -> new ExpirationEventAdapter(stub, 50, null));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationEventAdapter(stub, 0));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationEventAdapter(stub, 201));
    }
}
