package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.CONFLICT;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.NONE;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.canceled;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.inProgress;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.qos.logback.classic.Level;
import com.urbanmove.incidents.CapturedLogs;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** Los avisos de DynamoDB al guardar un relé llevan el correlationId de su incidencia. */
class RelayWarningsTest {

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final DynamoRelayQueue queue = new DynamoRelayQueue(
            new ItemReader(dynamo, "incidents"), new TransactionRunner(dynamo, pause -> { }), "incidents");

    @AutoClose
    private final CapturedLogs logs = CapturedLogs.of(TransactionRunner.class.getPackage());

    @AfterEach
    void clearLogContext() {
        MDC.clear();
    }

    @Test
    void eachCollisionIsLoggedWithTheCorrelationIdOfTheIncident() {
        MDC.put("correlationId", "previous");
        dynamo.failTransactionsWith(List.of(canceled(CONFLICT, NONE), inProgress()));
        assertEquals(new SaveResult.Saved(), save());
        assertEquals(2, logs.all().size());
        logs.all().forEach(event -> {
            assertEquals(Level.WARN, event.getLevel());
            assertEquals(CORRELATION_ID.toString(), event.getMDCPropertyMap().get("correlationId"));
        });
        assertEquals("previous", MDC.get("correlationId"));
    }

    @Test
    void theLogContextIsRestoredEvenIfSavingFails() {
        RuntimeException failure = new IllegalStateException("unexpected");
        dynamo.failTransactionsWith(List.of(failure, failure));
        assertThrows(IllegalStateException.class, this::save);
        assertNull(MDC.get("correlationId"));
        MDC.put("correlationId", "previous");
        assertThrows(IllegalStateException.class, this::save);
        assertEquals("previous", MDC.get("correlationId"));
    }

    private SaveResult save() {
        return queue.save(open(new Queued(T0)), 1);
    }
}
