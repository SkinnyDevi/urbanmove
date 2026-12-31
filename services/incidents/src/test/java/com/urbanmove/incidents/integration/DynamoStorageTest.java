package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.integration.LocalStack.DYNAMO;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.PersistencePorts.newKeyFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoRelayQueue;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.integration.LocalStack.TestTable;
import com.urbanmove.incidents.unit.PersistencePorts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndexDescription;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveDescription;
import software.amazon.awssdk.services.dynamodb.model.TimeToLiveStatus;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Qué hay guardado exactamente en DynamoDB y qué ocurre cuando no se puede escribir o leer. */
class DynamoStorageTest {

    /** Una transacción que falla no deja nada escrito: ni incidencia, ni relé, ni clave. */
    @Nested
    class FailedTransaction {

        private static final Open STORED = open(new Queued(T0));
        private static final IdempotencyRecord USED_KEY = newKeyFor(STORED);
        private static final Incident LINKED = STORED.withRelay(new Linked(ORDER_ID, 1));

        private final TestTable table = TestTable.create();
        private final PersistencePorts ports = table.ports(Clock.fixed(T0, ZoneOffset.UTC));
        private Map<String, Map<String, AttributeValue>> before;

        @BeforeEach
        void storeAnIncidentWithItsRelayAndKey() {
            ports.writer().create(STORED, USED_KEY);
            before = table.items();
            assertEquals(3, before.size());
        }

        @Test
        void creatingWithAUsedKeyWritesNothing() {
            Open other = open(new IncidentId("inc-0090"), new Queued(T0));
            assertEquals(new IncidentWriter.KeyAlreadyUsed(), ports.writer().create(other, USED_KEY));
            assertEquals(before, table.items());
        }

        @Test
        void creatingAnExistingIncidentWritesNothingAndIsPropagated() {
            Open sameId = open(INCIDENT_ID, new Queued(T0.plusSeconds(1)));
            assertThrows(TransactionCanceledException.class, () -> ports.writer().create(sameId, newKeyFor(sameId)));
            assertEquals(before, table.items());
        }

        @Test
        void updatingAnotherVersionWritesNothing() {
            assertEquals(new IncidentWriter.VersionConflict(), ports.writer().update(LINKED, 7, newKeyFor(LINKED)));
            assertEquals(before, table.items());
        }

        @Test
        void updatingWithAUsedKeyWritesNothing() {
            assertEquals(
                    new IncidentWriter.KeyAlreadyUsed(),
                    ports.writer().update(inProgress(new Linked(ORDER_ID, 1)), 1, USED_KEY));
            assertEquals(before, table.items());
        }

        @Test
        void savingARelayOverAnotherVersionWritesNothing() {
            assertEquals(new SaveResult.VersionConflict(), ports.queue().save(LINKED, 7));
            assertEquals(before, table.items());
        }
    }

    /** `RELAY#` existe, con el vencimiento actual, si y solo si el relé de la incidencia está pendiente. */
    @Nested
    class RelayItemLifecycle extends DynamoScenario {

        private static final MaintenanceFailure REFUSED = new MaintenanceFailure.Refused("forbidden");

        @Test
        void theRelayStaysQueuedUntilItsOrderIsLinked() {
            report(WithOrder.BREAKDOWN);
            assertRelay(Queued.class);
            maintenance.replyWith(new MaintenanceFailure.Unreachable());
            maintenance.beforeReplying(() -> assertRelay(Sending.class));
            sweep();
            assertRelay(Waiting.class);
            clock.advance(Duration.ofSeconds(30));
            sweep();
            assertRelay(Linked.class);
            act(new StartAction());
            act(new ResolveAction(RESOLUTION));
            assertRelay(Linked.class);
        }

        @Test
        void aRelaunchedRelayReturnsToTheQueueAndSurvivesTheClosing() {
            report(WithOrder.BREAKDOWN);
            maintenance.replyWith(REFUSED, new OpenOrderReply.ActiveOrder(ORDER_ID));
            sweep();
            assertRelay(Failed.class);
            act(new RetryRelayAction());
            assertRelay(Relaunched.class);
            act(new RejectAction(REASON));
            assertRelay(Relaunched.class);
            sweep();
            assertRelay(Linked.class);
        }

        @Test
        void closingCancelsARelayThatWasNeverSent() {
            report(WithOrder.VANDALISM);
            act(new StartAction());
            assertRelay(Queued.class);
            act(new ResolveAction(RESOLUTION));
            assertRelay(NotApplicable.class);
        }

        @Test
        void anIncidentWithoutOrderNeverHasARelay() {
            report(WithoutOrder.MISSING_VEHICLE);
            assertRelay(NotApplicable.class);
            act(new StartAction());
            assertRelay(NotApplicable.class);
        }

        @Test
        void eachOperationStoresItsKeyFor24Hours() {
            report(WithoutOrder.MISSING_VEHICLE);
            act(new StartAction());
            var expirations = table.items().entrySet().stream()
                    .filter(item -> item.getValue().containsKey("expiresAt"))
                    .toList();
            assertEquals(2, expirations.size());
            String tomorrow = Long.toString(T0.plus(Duration.ofHours(24)).getEpochSecond());
            expirations.forEach(item -> {
                assertEquals("IDEMPOTENCY", item.getKey().split("#")[0]);
                assertEquals(AttributeValue.fromN(tomorrow), item.getValue().get("expiresAt"));
            });
        }

        private void act(IncidentAction action) {
            assertInstanceOf(PerformIncidentAction.Outcome.Applied.class, perform(action));
        }

        private void assertRelay(Class<? extends MaintenanceRelay> expected) {
            MaintenanceRelay relay = assertInstanceOf(expected, stored().relay());
            Optional<String> position = Optional.ofNullable(table.items().get("RELAY#" + INCIDENT_ID.value()))
                    .map(item -> item.get("gsi1sk").s());
            assertEquals(
                    relay instanceof Pending pending ? Optional.of(positionOf(pending)) : Optional.empty(),
                    position);
        }

        private static String positionOf(Pending pending) {
            Instant dueAt = pending.dueAt().truncatedTo(ChronoUnit.MILLIS);
            return dueAt + "#" + INCIDENT_ID.value();
        }
    }

    /** Creación de la tabla en local, también desde varias réplicas a la vez. */
    @Nested
    class TableCreation {

        private static final int REPLICAS = 8;

        private final String name = "urbanmove-incidents-" + UUID.randomUUID();
        private final IncidentsTable table = new IncidentsTable(DYNAMO, name);

        @Test
        void manyReplicasAtOncePrepareTheSameTable() throws Exception {
            List<Future<?>> creations = new ArrayList<>();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int replica = 0; replica < REPLICAS; replica++) {
                    creations.add(executor.submit(table::createIfMissing));
                }
            }
            for (Future<?> creation : creations) {
                creation.get();
            }
            assertEquals(TimeToLiveStatus.ENABLED, expiration().timeToLiveStatus());
            assertEquals("expiresAt", expiration().attributeName());
        }

        @Test
        void theTableHasTheApprovedKeysAndIndexes() {
            table.createIfMissing();
            TableDescription description = DYNAMO.describeTable(request -> request.tableName(name)).table();
            assertEquals(BillingMode.PAY_PER_REQUEST, description.billingModeSummary().billingMode());
            assertEquals(List.of("pk"), namesOf(description.keySchema()));
            assertEquals(2, description.globalSecondaryIndexes().size());
            for (GlobalSecondaryIndexDescription index : description.globalSecondaryIndexes()) {
                assertEquals(List.of(index.indexName() + "pk", index.indexName() + "sk"), namesOf(index.keySchema()));
                assertEquals(ProjectionType.ALL, index.projection().projectionType());
            }
        }

        @Test
        void anExistingTableKeepsItsData() {
            table.createIfMissing();
            PersistencePorts ports = new TestTable(name).ports(Clock.systemUTC());
            Incident incident = open(new Queued(T0));
            ports.seed(incident);
            table.createIfMissing();
            assertEquals(incident, ports.stored(INCIDENT_ID));
        }

        private TimeToLiveDescription expiration() {
            return DYNAMO.describeTimeToLive(request -> request.tableName(name)).timeToLiveDescription();
        }

        private static List<String> namesOf(List<KeySchemaElement> keys) {
            return keys.stream().map(KeySchemaElement::attributeName).toList();
        }
    }

    /** Relés cuya incidencia no se puede leer: se registran y no detienen a los demás. */
    @Nested
    class UnreadableQueue {

        private final Logger logger = (Logger) LoggerFactory.getLogger(DynamoRelayQueue.class);
        private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
        private final TestTable table = TestTable.create();
        private final PersistencePorts ports = table.ports(Clock.systemUTC());

        @BeforeEach
        void captureLogs() {
            logs.start();
            logger.addAppender(logs);
        }

        @AfterEach
        void releaseLogs() {
            logger.detachAppender(logs);
        }

        @Test
        void theOldestUnreadableIncidentsDoNotBlockTheQueue() {
            seed("inc-1", 1);
            seed("inc-2", 2);
            seed("inc-3", 3);
            Incident readable = seed("inc-4", 4);
            table.overwrite("INCIDENT#inc-1", "status", "BROKEN");
            table.delete("INCIDENT#inc-2");
            table.overwrite("RELAY#inc-3", "incidentId", "broken");
            assertEquals(List.of(readable), ports.queue().findDue(T0.plusSeconds(60), 1));
            assertEquals(List.of("INCIDENT#inc-1", "INCIDENT#inc-2", "RELAY#inc-3"), loggedItems());
            assertEquals(List.of(Level.ERROR), logs.list.stream().map(ILoggingEvent::getLevel).distinct().toList());
        }

        private Incident seed(String incidentId, int dueInSeconds) {
            Incident incident = open(new IncidentId(incidentId), new Queued(T0.plusSeconds(dueInSeconds)));
            ports.seed(incident);
            return incident;
        }

        private List<Object> loggedItems() {
            return logs.list.stream().map(event -> event.getKeyValuePairs().getFirst().value).toList();
        }
    }
}
