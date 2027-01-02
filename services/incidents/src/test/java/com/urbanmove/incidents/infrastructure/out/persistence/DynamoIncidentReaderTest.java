package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader.ListResult;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemKey.KeyLimit;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemReader.IndexPartition;
import com.urbanmove.incidents.unit.IncidentListingContract.Filters;
import com.urbanmove.incidents.unit.IncidentListingContract.ListedIncident;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

/** Consultas cuando los índices van por detrás de los datos o reparten el resultado en varios lotes. */
class DynamoIncidentReaderTest {

    private static final ListedIncident MOVING = ListedIncident.at("inc-2", T0.plusMillis(2));
    private static final ListedIncident OLDER = ListedIncident.at("inc-1", T0.plusMillis(1));
    private static final ListedIncident OLDEST = ListedIncident.at("inc-0", T0);

    private final FakeDynamoDb dynamo = new FakeDynamoDb();
    private final DynamoIncidentReader reader = new DynamoIncidentReader(dynamo, "incidents");
    private final DynamoRelayQueue queue = new DynamoRelayQueue(dynamo, "incidents");

    @Test
    void anIncidentSeenInTwoStatesIsListedOnceWithItsLastVersion() {
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(MOVING.open()), item(OLDER.open()));
        dynamo.addBatch(IndexPartition.ofState(State.IN_PROGRESS), item(MOVING.as(State.IN_PROGRESS)));
        IncidentPage page = firstPage(10);
        assertEquals(List.of(MOVING.as(State.IN_PROGRESS), OLDER.open()), page.items());
    }

    @Test
    void aRepeatedIncidentDoesNotCountAsAnotherPage() {
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(MOVING.open()));
        dynamo.addBatch(IndexPartition.ofState(State.IN_PROGRESS), item(MOVING.as(State.IN_PROGRESS)));
        assertEquals(Optional.empty(), firstPage(1).nextCursor());
    }

    @Test
    void anEmptyBatchIsNotTheEndOfThePartition() {
        dynamo.addBatch(IndexPartition.ofState(State.OPEN));
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(MOVING.open()));
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(OLDER.open()));
        assertEquals(List.of(MOVING.open(), OLDER.open()), firstPage(10).items());
    }

    @Test
    void aFullPageDoesNotReadMoreBatches() {
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(MOVING.open()), item(OLDER.open()));
        dynamo.addBatch(IndexPartition.ofState(State.OPEN), item(OLDEST.open()));
        assertTrue(firstPage(1).nextCursor().isPresent());
        assertEquals(State.values().length, dynamo.queries.size());
    }

    @Test
    void onlyThePartitionsOfTheRequestedStatesAreQueried() {
        reader.list(Filters.states(State.REJECTED, State.OPEN), new PageRequest(new Limit(1), Optional.empty()));
        assertEquals(List.of("STATUS#OPEN", "STATUS#REJECTED"), dynamo.queries.stream()
                .map(query -> query.expressionAttributeValues().get(":gsi1pk").s())
                .toList());
    }

    @Test
    void theQueueUsesTheCurrentIncidentAndNotWhatTheIndexRemembers() {
        Incident linked = enqueue("inc-1", new Queued(T0)).withRelay(new Linked(ORDER_ID, 1));
        Incident claimed = enqueue("inc-2", new Queued(T0))
                .withRelay(new Sending(1, T0.plusSeconds(30), Optional.empty()));
        Incident relaunched = enqueue("inc-3", new Queued(T0)).withRelay(new Relaunched(T0));
        List.of(linked, claimed, relaunched).forEach(incident -> dynamo.put(item(incident)));
        assertEquals(List.of(relaunched), queue.findDue(T0, 1));
    }

    @Test
    void everyReadByKeyIsConsistent() {
        Incident queued = enqueue("inc-1", new Queued(T0));
        assertEquals(List.of(queued), queue.findDue(T0, 1));
        reader.findById(INCIDENT_ID);
        new DynamoIdempotencyStore(dynamo, "incidents").find(UUID.randomUUID());
        assertEquals(3, dynamo.reads.size());
        assertTrue(dynamo.reads.stream().allMatch(GetItemRequest::consistentRead));
    }

    /** DynamoDB rechazaría la petición entera, así que una clave de más de 2048 bytes no le llega. */
    @ParameterizedTest
    @CsvSource({"2048, 1", "2049, 0"})
    void aLongIncidentKeyIsNotRead(int keyLength, int calls) {
        reader.findById(new IncidentId("inc-" + "a".repeat(keyLength - "INCIDENT#inc-".length())));
        assertEquals(calls, dynamo.reads.size());
    }

    @ParameterizedTest
    @CsvSource({"2048, 1", "2049, 0"})
    void aLongUserPartitionIsNotQueried(int keyLength, int calls) {
        UserId userId = new UserId("usr-" + "a".repeat(keyLength - "USER#usr-".length()));
        reader.list(Filters.NONE.reportedBy(userId), new PageRequest(new Limit(1), Optional.empty()));
        assertEquals(calls, dynamo.queries.size());
    }

    /** DynamoDB cuenta bytes: esta letra ocupa dos. */
    @ParameterizedTest
    @CsvSource({"PARTITION, 1024", "SORT, 512"})
    void theLimitsAreInBytes(KeyLimit limit, int longest) {
        assertTrue(limit.admits("\u00f1".repeat(longest)));
        assertFalse(limit.admits("\u00f1".repeat(longest) + "a"));
    }

    private Incident enqueue(String incidentId, Pending relay) {
        Incident incident = open(new IncidentId(incidentId), relay);
        dynamo.put(item(incident));
        dynamo.addBatch(
                IndexPartition.ofPendingRelays(), RelayItem.of(incident.report().incidentId(), relay).item());
        return incident;
    }

    private IncidentPage firstPage(int limit) {
        PageRequest page = new PageRequest(new Limit(limit), Optional.empty());
        return assertInstanceOf(ListResult.Listed.class, reader.list(Filters.NONE, page)).page();
    }

    private static Item item(Incident incident) {
        return IncidentItem.of(incident).item();
    }
}
