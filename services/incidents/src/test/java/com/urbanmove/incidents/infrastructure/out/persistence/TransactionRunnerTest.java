package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.CONDITION;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.CONFLICT;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.NONE;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.canceled;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.infrastructure.out.persistence.TableWrites.GuardedWrite.Guard;
import com.urbanmove.incidents.infrastructure.out.persistence.TableWrites.GuardedWrite;
import com.urbanmove.incidents.infrastructure.out.persistence.TransactionRunner.TransactionResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.dynamodb.model.InternalServerErrorException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Reintentos, tokens y significado de cada cancelación de una transacción. */
class TransactionRunnerTest {

    private static final TableWrites TABLE = new TableWrites("incidents");
    private static final Open INCIDENT = open(new Queued(T0));
    private static final GuardedWrite KEY =
            TABLE.useKey(new IdempotencyRecord(UUID.randomUUID(), "fingerprint", INCIDENT_ID), T0);
    private static final GuardedWrite VERSION = TABLE.replaceIncident(INCIDENT, 1);
    private static final GuardedWrite RELAY = TABLE.syncRelay(INCIDENT);
    private static final List<GuardedWrite> WRITES = List.of(KEY, VERSION, RELAY);

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final List<Duration> pauses = new ArrayList<>();
    private final TransactionRunner runner = new TransactionRunner(dynamo, pauses::add);

    @Test
    void aCommittedTransactionIsSentOnce() {
        assertEquals(new TransactionResult.Committed(), runner.run(WRITES));
        assertEquals(1, tokens().size());
        assertEquals(List.of(), pauses);
    }

    @Test
    void aConflictIsRetriedWithANewTokenAfterAShortPause() {
        dynamo.failTransactionsWith(List.of(canceled(NONE, CONFLICT, NONE)));
        assertEquals(new TransactionResult.Committed(), runner.run(WRITES));
        assertEquals(2, tokens().size());
        assertNotEquals(tokens().getFirst(), tokens().getLast());
        assertEquals(1, pauses.size());
        assertTrue(pauses.getFirst().compareTo(TransactionRunner.MIN_PAUSE) >= 0);
        assertTrue(pauses.getFirst().compareTo(TransactionRunner.MAX_PAUSE) <= 0);
    }

    @Test
    void aTransactionInProgressIsRepeatedWithTheSameToken() {
        dynamo.failTransactionsWith(List.of(inProgress()));
        assertEquals(new TransactionResult.Committed(), runner.run(WRITES));
        assertEquals(2, tokens().size());
        assertEquals(tokens().getFirst(), tokens().getLast());
        assertEquals(1, pauses.size());
    }

    @Test
    void theTokenOfTheLastConflictIsKeptWhileItIsInProgress() {
        dynamo.failTransactionsWith(List.of(canceled(CONFLICT, NONE, NONE), inProgress()));
        assertEquals(new TransactionResult.Committed(), runner.run(WRITES));
        assertNotEquals(tokens().get(0), tokens().get(1));
        assertEquals(tokens().get(1), tokens().get(2));
    }

    @Test
    void theRetriesAreBounded() {
        for (RuntimeException collision : List.of(canceled(CONFLICT, CONFLICT, NONE), inProgress())) {
            dynamo.transactions.clear();
            pauses.clear();
            dynamo.failTransactionsWith(Collections.nCopies(TransactionRunner.MAX_ATTEMPTS, collision));
            assertEquals(new TransactionResult.Contended(), runner.run(WRITES));
            assertEquals(TransactionRunner.MAX_ATTEMPTS, tokens().size());
            assertEquals(TransactionRunner.MAX_ATTEMPTS - 1, pauses.size());
        }
    }

    @Test
    void aFailedConditionIsNotRetriedEvenWithAConflict() {
        TransactionCanceledException cause = canceled(CONFLICT, CONDITION, CONFLICT);
        dynamo.failTransactionsWith(List.of(cause));
        assertEquals(new TransactionResult.GuardFailed(Guard.EXPECTED_VERSION, cause), runner.run(WRITES));
        assertEquals(1, tokens().size());
    }

    @Test
    void aUsedKeyCountsBeforeAnyOtherConditionInAnyOrder() {
        TransactionCanceledException cause = canceled(CONDITION, CONDITION);
        for (List<GuardedWrite> writes : List.of(List.of(KEY, VERSION), List.of(VERSION, KEY))) {
            dynamo.failTransactionsWith(List.of(cause));
            assertEquals(new TransactionResult.GuardFailed(Guard.UNUSED_KEY, cause), runner.run(writes));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ThrottlingError", "ProvisionedThroughputExceeded", "ValidationError", NONE})
    void anyOtherCancellationIsPropagatedWithoutRetrying(String code) {
        TransactionCanceledException cause = canceled(code.equals(NONE) ? NONE : CONFLICT, code, NONE);
        dynamo.failTransactionsWith(List.of(cause));
        assertSame(cause, assertThrows(TransactionCanceledException.class, () -> runner.run(WRITES)));
        assertEquals(1, tokens().size());
    }

    @Test
    void aFailureThatIsNotACollisionIsPropagated() {
        RuntimeException failure = InternalServerErrorException.builder().message("Internal").build();
        dynamo.failTransactionsWith(List.of(failure));
        assertSame(failure, assertThrows(InternalServerErrorException.class, () -> runner.run(WRITES)));
        assertEquals(1, tokens().size());
    }

    private List<String> tokens() {
        return dynamo.transactions.stream().map(TransactWriteItemsRequest::clientRequestToken).toList();
    }
}
