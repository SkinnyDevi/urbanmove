package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.PersistencePorts.newKeyFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue.SaveResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Comportamiento que toda persistencia debe cumplir al guardar y leer por clave. */
public abstract class IncidentStoreContract {

    private static final Open REPORTED = open(new Queued(T0));
    private static final IdempotencyRecord KEY = newKeyFor(REPORTED);

    private final PersistencePorts ports = newPorts();

    protected abstract PersistencePorts newPorts();

    @Test
    void aCreatedIncidentAndItsKeyAreFound() {
        assertEquals(new IncidentWriter.Saved(), ports.writer().create(REPORTED, KEY));
        assertEquals(new Lookup.Found<>(REPORTED), ports.reader().findById(INCIDENT_ID));
        assertEquals(new Lookup.Found<>(KEY), ports.keys().find(KEY.key()));
    }

    @Test
    void unknownIncidentsAndKeysAreNotFound() {
        assertEquals(new Lookup.NotFound<>(), ports.reader().findById(INCIDENT_ID));
        assertEquals(new Lookup.NotFound<>(), ports.keys().find(UUID.randomUUID()));
    }

    @ParameterizedTest
    @ValueSource(ints = {2_038, 2_039, 100_000})
    void anIdOfAnyLengthIsJustUnknown(int length) {
        IncidentId longId = new IncidentId("inc-" + "a".repeat(length - 4));
        assertEquals(new Lookup.NotFound<>(), ports.reader().findById(longId));
    }

    @Test
    void aUsedKeyDoesNotCreateAnotherIncident() {
        ports.writer().create(REPORTED, KEY);
        Open other = open(new IncidentId("inc-0090"), new Queued(T0));
        IdempotencyRecord sameKey = new IdempotencyRecord(KEY.key(), "other", other.report().incidentId());
        assertEquals(new IncidentWriter.KeyAlreadyUsed(), ports.writer().create(other, sameKey));
        assertEquals(new Lookup.NotFound<>(), ports.reader().findById(other.report().incidentId()));
        assertEquals(new Lookup.Found<>(KEY), ports.keys().find(KEY.key()));
    }

    @Test
    void aRepeatedIncidentIdIsAnUnexpectedErrorThatSavesNothing() {
        ports.seed(inProgress(new Queued(T0)));
        assertThrows(RuntimeException.class, () -> ports.writer().create(REPORTED, KEY));
        assertEquals(inProgress(new Queued(T0)), ports.stored(INCIDENT_ID));
        assertEquals(new Lookup.NotFound<>(), ports.keys().find(KEY.key()));
    }

    @Test
    void anUpdateReplacesTheExpectedVersion() {
        ports.seed(REPORTED);
        Incident next = inProgress(new Queued(T0));
        assertEquals(new IncidentWriter.Saved(), ports.writer().update(next, 1, KEY));
        assertEquals(next, ports.stored(INCIDENT_ID));
        assertEquals(new Lookup.Found<>(KEY), ports.keys().find(KEY.key()));
    }

    @Test
    void anUpdateOverAnotherVersionSavesNothing() {
        ports.seed(REPORTED);
        assertEquals(new IncidentWriter.VersionConflict(), ports.writer().update(inProgress(new Queued(T0)), 2, KEY));
        assertEquals(REPORTED, ports.stored(INCIDENT_ID));
        assertEquals(new Lookup.NotFound<>(), ports.keys().find(KEY.key()));
    }

    @Test
    void aUsedKeyIsReportedBeforeAStaleVersion() {
        ports.writer().create(REPORTED, KEY);
        assertEquals(new IncidentWriter.KeyAlreadyUsed(), ports.writer().update(inProgress(new Queued(T0)), 9, KEY));
        assertEquals(REPORTED, ports.stored(INCIDENT_ID));
    }

    @Test
    void aRelayChangeIsSavedOnlyOverTheExpectedVersion() {
        ports.seed(REPORTED);
        Incident waiting = REPORTED.withRelay(new Waiting(1, ERROR, T0.plusNanos(1)));
        assertEquals(new SaveResult.VersionConflict(), ports.queue().save(waiting, 2));
        assertEquals(REPORTED, ports.stored(INCIDENT_ID));
        assertEquals(new SaveResult.Saved(), ports.queue().save(waiting, 1));
        assertEquals(waiting, ports.stored(INCIDENT_ID));
    }

    @Test
    void aMissingIncidentNeverHasTheExpectedVersion() {
        Incident missing = inProgress(new Linked(ORDER_ID, 1));
        assertEquals(new IncidentWriter.VersionConflict(), ports.writer().update(missing, 1, KEY));
        assertEquals(new SaveResult.VersionConflict(), ports.queue().save(missing, 1));
        assertEquals(new Lookup.NotFound<>(), ports.reader().findById(INCIDENT_ID));
    }

    @Test
    void ofManyWritesOverTheSameVersionExactlyOneIsSaved() throws Exception {
        ports.seed(REPORTED);
        List<Callable<SaveResult>> writes = new ArrayList<>();
        for (int attempts = 1; attempts <= 20; attempts++) {
            Incident linked = REPORTED.withRelay(new Linked(ORDER_ID, attempts));
            writes.add(() -> ports.queue().save(linked, 1));
        }
        int saved = 0;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<SaveResult> result : executor.invokeAll(writes)) {
                saved += result.get() instanceof SaveResult.Saved ? 1 : 0;
            }
        }
        assertEquals(1, saved);
        assertEquals(2, ports.stored(INCIDENT_ID).version());
    }
}
