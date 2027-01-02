package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Comportamiento que toda cola de relés debe cumplir. */
public abstract class RelayQueueContract {

    private static final Instant NOW = T0.plusSeconds(60).plusNanos(500_500);

    private final PersistencePorts ports = newPorts();

    protected abstract PersistencePorts newPorts();

    @Test
    void everyPendingRelayComesOutInDueOrder() {
        Incident waiting = seed("inc-1", new Waiting(1, ERROR, T0.plusSeconds(4)));
        Incident sending = seed("inc-2", new Sending(1, T0.plusSeconds(3), Optional.empty()));
        Incident relaunched = seed("inc-3", new Relaunched(T0.plusSeconds(2)));
        Incident queued = seed("inc-4", new Queued(T0.plusSeconds(1)));
        assertEquals(List.of(queued, relaunched, sending, waiting), ports.queue().findDue(NOW, 10));
    }

    @Test
    void finishedRelaysAreNotInTheQueue() {
        seed("inc-1", new Linked(ORDER_ID, 1));
        seed("inc-2", new Failed(5, ERROR));
        assertEquals(List.of(), ports.queue().findDue(NOW, 10));
    }

    @Test
    void aClosedIncidentKeepsItsPendingRelayInTheQueue() {
        Incident reported = open(new IncidentId("inc-1"), new Queued(T0));
        Incident closed = new Rejected(
                reported.report(), new Unassigned(), REASON, T0, new Waiting(1, ERROR, T0), 2);
        ports.seed(closed);
        assertEquals(List.of(closed), ports.queue().findDue(NOW, 10));
    }

    @Test
    void aRelayIsDueFromItsExactInstant() {
        Incident justBefore = seed("inc-1", new Queued(NOW.minusNanos(1)));
        Incident exactly = seed("inc-2", new Queued(NOW));
        seed("inc-3", new Queued(NOW.plusNanos(1)));
        seed("inc-4", new Queued(NOW.plusSeconds(1)));
        assertEquals(List.of(justBefore, exactly), ports.queue().findDue(NOW, 10));
    }

    @Test
    void theOldestRelaysComeOutWhenThereAreMoreThanTheLimit() {
        Incident third = seed("inc-1", new Queued(T0.plusSeconds(3)));
        Incident first = seed("inc-2", new Queued(T0.plusSeconds(1)));
        Incident second = seed("inc-3", new Queued(T0.plusSeconds(2)));
        assertEquals(List.of(first), ports.queue().findDue(NOW, 1));
        assertEquals(List.of(first, second), ports.queue().findDue(NOW, 2));
        assertEquals(List.of(first, second, third), ports.queue().findDue(NOW, 3));
    }

    @Test
    void aRelayDueLaterInTheSameMillisecondDoesNotTakeThePlaceOfADueOne() {
        seed("inc-1", new Queued(NOW.plusNanos(1)));
        Incident due = seed("inc-2", new Queued(NOW));
        assertEquals(List.of(due), ports.queue().findDue(NOW, 1));
    }

    @Test
    void savingARelayMovesItInTheQueue() {
        Incident queued = seed("inc-1", new Queued(T0));
        Incident claimed = queued.withRelay(new Sending(1, NOW.plusSeconds(30), Optional.empty()));
        ports.queue().save(claimed, 1);
        assertEquals(List.of(), ports.queue().findDue(NOW, 10));
        assertEquals(List.of(claimed), ports.queue().findDue(NOW.plusSeconds(30), 10));
        ports.queue().save(claimed.withRelay(new Linked(ORDER_ID, 1)), 2);
        assertEquals(List.of(), ports.queue().findDue(NOW.plusSeconds(30), 10));
    }

    private Incident seed(String incidentId, MaintenanceRelay relay) {
        Incident incident = open(new IncidentId(incidentId), relay);
        ports.seed(incident);
        return incident;
    }
}
