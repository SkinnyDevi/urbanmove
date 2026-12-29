package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.persistence.PersistencePorts.newKeyFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Una transacción que falla no deja nada escrito: ni incidencia, ni relé, ni clave. */
class FailedTransactionTest {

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
