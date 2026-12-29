package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.IncidentSamples.report;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import com.urbanmove.incidents.architecture.model.relay.Pending;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;

/** Cada operación escribe todos sus elementos en una única transacción, así que una caída no los separa. */
class TransactionContentsTest {

    private static final IdempotencyRecord KEY = new IdempotencyRecord(UUID.randomUUID(), "fingerprint", INCIDENT_ID);
    private static final String PUT_KEY = "Put IDEMPOTENCY#" + KEY.key();
    private static final String PUT_INCIDENT = "Put INCIDENT#inc-0089";
    private static final String PUT_RELAY = "Put RELAY#inc-0089";
    private static final String DELETE_RELAY = "Delete RELAY#inc-0089";

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final DynamoIncidentWriter writer = new DynamoIncidentWriter(dynamo, "incidents", Clock.systemUTC());
    private final DynamoRelayQueue queue = new DynamoRelayQueue(dynamo, "incidents");

    @Test
    void creatingWritesTheKeyTheIncidentAndItsRelayTogether() {
        writer.create(open(new Queued(T0)), KEY);
        assertOnlyTransaction(PUT_KEY, PUT_INCIDENT, PUT_RELAY);
    }

    @Test
    void creatingWithoutOrderWritesNoRelay() {
        writer.create(Open.from(report(IncidentType.WithoutOrder.MISSING_VEHICLE)), KEY);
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
                dynamo.transactions.stream().map(TransactionContentsTest::writesOf).toList();
        assertEquals(List.of(Stream.of(writes).sorted().toList()), sent);
    }

    private static List<String> writesOf(TransactWriteItemsRequest transaction) {
        return transaction.transactItems().stream().map(TransactionContentsTest::describe).sorted().toList();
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
