package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.CONDITION;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.CONFLICT;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.NONE;
import static com.urbanmove.incidents.infrastructure.out.persistence.Cancellations.canceled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Resultado de cada puerto según cómo termina su transacción. */
class TransactionOutcomesTest {

    private static final Open INCIDENT = open(new Queued(T0));
    private static final IdempotencyRecord KEY = new IdempotencyRecord(UUID.randomUUID(), "fingerprint", INCIDENT_ID);

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final TransactionRunner transactions = new TransactionRunner(dynamo, duration -> { });
    private final DynamoIncidentWriter writer =
            new DynamoIncidentWriter(transactions, "incidents", Clock.systemUTC());
    private final DynamoRelayQueue queue =
            new DynamoRelayQueue(new ItemReader(dynamo, "incidents"), transactions, "incidents");

    @Test
    void aUsedKeyWinsOverEveryOtherReason() {
        cancelWith(CONDITION, CONDITION, CONFLICT);
        assertEquals(new IncidentWriter.KeyAlreadyUsed(), writer.create(INCIDENT, KEY));
        cancelWith(CONDITION, CONDITION, CONFLICT);
        assertEquals(new IncidentWriter.KeyAlreadyUsed(), writer.update(INCIDENT, 1, KEY));
    }

    @Test
    void anotherVersionWinsOverAConflict() {
        cancelWith(CONFLICT, CONDITION, CONFLICT);
        assertEquals(new IncidentWriter.VersionConflict(), writer.update(INCIDENT, 1, KEY));
        cancelWith(CONDITION, CONFLICT);
        assertEquals(new SaveResult.VersionConflict(), queue.save(INCIDENT, 1));
    }

    @Test
    void exhaustedConflictsAreTransient() {
        conflictInEveryAttempt();
        assertEquals(new IncidentWriter.TransientConflict(), writer.create(INCIDENT, KEY));
        conflictInEveryAttempt();
        assertEquals(new IncidentWriter.TransientConflict(), writer.update(INCIDENT, 1, KEY));
        conflictInEveryAttempt();
        assertEquals(new SaveResult.TransientConflict(), queue.save(INCIDENT, 1));
    }

    @Test
    void aFailedConditionThatTheOperationDoesNotExpectIsPropagated() {
        assertPropagated(cancelWith(NONE, CONDITION, NONE), () -> writer.create(INCIDENT, KEY));
        assertPropagated(cancelWith(NONE, NONE, CONDITION), () -> writer.create(INCIDENT, KEY));
        assertPropagated(cancelWith(NONE, NONE, CONDITION), () -> writer.update(INCIDENT, 1, KEY));
        assertPropagated(cancelWith(NONE, CONDITION), () -> queue.save(INCIDENT, 1));
    }

    private TransactionCanceledException cancelWith(String... codes) {
        TransactionCanceledException cause = canceled(codes);
        dynamo.failTransactionsWith(List.of(cause));
        return cause;
    }

    private void conflictInEveryAttempt() {
        dynamo.failTransactionsWith(
                Collections.nCopies(TransactionRunner.MAX_ATTEMPTS, canceled(NONE, CONFLICT, NONE)));
    }

    private static void assertPropagated(TransactionCanceledException cause, Executable write) {
        assertSame(cause, assertThrows(TransactionCanceledException.class, write));
    }
}
