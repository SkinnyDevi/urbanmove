package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.CONDITION;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.CONFLICT;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.NONE;
import static com.urbanmove.incidents.infrastructure.out.persistence.FakeDynamoDb.canceled;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.qos.logback.classic.Level;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import com.urbanmove.incidents.infrastructure.logging.CapturedLogs;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.MDC;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Transacciones de los puertos de escritura: qué guardan juntas y qué significa cada final. */
class TransactionsTest {

    private static final IdempotencyRecord KEY = new IdempotencyRecord(UUID.randomUUID(), "fingerprint", INCIDENT_ID);

    private final FakeDynamoDb dynamo = new FakeDynamoDb();

    /** Cada operación escribe todos sus elementos en una única transacción, así que una caída no los separa. */
    @Nested
    class Contents {

        private static final String PUT_KEY = "Put IDEMPOTENCY#" + KEY.key();
        private static final String PUT_INCIDENT = "Put INCIDENT#inc-0089";
        private static final String PUT_RELAY = "Put RELAY#inc-0089";
        private static final String DELETE_RELAY = "Delete RELAY#inc-0089";

        private final DynamoIncidentWriter writer = new DynamoIncidentWriter(dynamo, "incidents", Clock.systemUTC());
        private final DynamoRelayQueue queue = new DynamoRelayQueue(dynamo, "incidents");

        @Test
        void creatingWritesTheKeyTheIncidentAndItsRelayTogether() {
            writer.create(open(new Queued(T0)), KEY);
            assertOnlyTransaction(PUT_KEY, PUT_INCIDENT, PUT_RELAY);
        }

        @Test
        void creatingWithoutOrderWritesNoRelay() {
            writer.create(Open.from(report(WithoutOrder.MISSING_VEHICLE)), KEY);
            assertOnlyTransaction(PUT_KEY, PUT_INCIDENT);
        }

        @ParameterizedTest
        @MethodSource("relays")
        void updatingWritesTheKeyTheIncidentAndItsRelayTogether(MaintenanceRelay relay) {
            writer.update(inProgress(relay), 1, KEY);
            assertOnlyTransaction(PUT_KEY, PUT_INCIDENT, relayWriteFor(relay));
        }

        @ParameterizedTest
        @MethodSource("relays")
        void savingWritesTheIncidentAndItsRelayTogether(MaintenanceRelay relay) {
            queue.save(inProgress(relay), 1);
            assertOnlyTransaction(PUT_INCIDENT, relayWriteFor(relay));
        }

        private static Stream<MaintenanceRelay> relays() {
            return Stream.of(
                    new Queued(T0),
                    new Sending(1, T0, Optional.empty()),
                    new Waiting(1, ERROR, T0),
                    new Relaunched(T0),
                    new Linked(ORDER_ID, 1),
                    new Failed(5, ERROR));
        }

        private static String relayWriteFor(MaintenanceRelay relay) {
            return relay instanceof Pending ? PUT_RELAY : DELETE_RELAY;
        }

        /** Compara todas las transacciones enviadas, sin importar el orden de las escrituras dentro de cada una. */
        private void assertOnlyTransaction(String... writes) {
            List<List<String>> sent =
                    dynamo.transactions.stream().map(Contents::writesOf).toList();
            assertEquals(List.of(Stream.of(writes).sorted().toList()), sent);
        }

        private static List<String> writesOf(TransactWriteItemsRequest transaction) {
            return transaction.transactItems().stream().map(Contents::describe).sorted().toList();
        }

        private static String describe(TransactWriteItem write) {
            if (write.put() != null) {
                return "Put " + write.put().item().get("pk").s();
            }
            if (write.delete() != null) {
                return "Delete " + write.delete().key().get("pk").s();
            }
            throw new AssertionError("Unexpected write " + write);
        }
    }

    /** Resultado de cada puerto según cómo termina su transacción, y avisos con el correlationId de la incidencia. */
    @Nested
    class Outcomes {

        private static final Open INCIDENT = open(new Queued(T0));

        private final TransactionRunner transactions = new TransactionRunner(dynamo, duration -> { });
        private final DynamoIncidentWriter writer =
                new DynamoIncidentWriter(transactions, "incidents", Clock.systemUTC());
        private final DynamoRelayQueue queue =
                new DynamoRelayQueue(new ItemReader(dynamo, "incidents"), transactions, "incidents");

        @AutoClose
        private final CapturedLogs logs = CapturedLogs.of(TransactionRunner.class.getPackage());

        @AfterEach
        void clearLogContext() {
            MDC.clear();
        }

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

        @Test
        void eachCollisionIsLoggedWithTheCorrelationIdOfTheIncident() {
            MDC.put("correlationId", "previous");
            dynamo.failTransactionsWith(List.of(canceled(CONFLICT, NONE), FakeDynamoDb.inProgress()));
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

        private SaveResult save() {
            return queue.save(INCIDENT, 1);
        }
    }
}
