package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.Reject;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.Start;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Command;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Outcome;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Acciones que chocan con otra escritura sobre la misma incidencia. */
class SimultaneousActionsTest {

    private static final Command START = command(new Start());
    private static final Linked LINKED = new Linked(ORDER_ID, 1);

    private final InMemoryIncidentStore store = new InMemoryIncidentStore();
    private final PerformIncidentActionUseCase actions =
            new PerformIncidentActionUseCase(store, store, store, new MutableClock(T0));

    @BeforeEach
    void storeOneIncident() {
        store.put(open(new Queued(T0)));
    }

    @Test
    void anActionIsReappliedOverARelayChangeWithoutLosingIt() {
        store.beforeNextWrite(() -> changeRelay(LINKED));
        Incident started = assertInstanceOf(Outcome.Applied.class, actions.execute(START)).incident();
        assertEquals(started, store.only());
        assertEquals(LINKED, started.relay());
        assertEquals(3, started.version());
    }

    @Test
    void fourConflictsAreResolvedAndTheFifthIsReported() {
        interruptWrites(4);
        assertInstanceOf(Outcome.Applied.class, actions.execute(START));
        store.put(open(new Queued(T0)));
        interruptWrites(5);
        assertEquals(new Outcome.ConcurrentConflict(), actions.execute(command(new Start())));
        assertInstanceOf(Open.class, store.only());
    }

    @Test
    void transientConflictsAreAlsoRetried() {
        store.failNextWrites(4);
        assertInstanceOf(Outcome.Applied.class, actions.execute(START));
    }

    @Test
    void anActionThatStopsBeingLegalIsAnInvalidTransition() {
        store.beforeNextWrite(() -> actions.execute(command(new Reject(REASON))));
        Outcome outcome = actions.execute(START);
        ActionRejection rejection = new ActionRejection(new Start(), ActionRejection.Cause.INCIDENT_STATE);
        Rejected rejected = assertInstanceOf(Rejected.class, store.only());
        assertEquals(new Outcome.InvalidTransition(rejected, rejection), outcome);
    }

    @Test
    void anIdenticalRequestThatWinsTheWriteMakesThisOneAReplay() {
        store.beforeNextWrite(() -> actions.execute(START));
        Outcome outcome = actions.execute(START);
        assertEquals(new Outcome.Replayed(store.only()), outcome);
        assertEquals(2, store.only().version());
    }

    @Test
    void anIdenticalRequestThatWinsBeforeTheReadMakesThisOneAReplay() {
        store.beforeNextRead(() -> actions.execute(START));
        assertInstanceOf(Outcome.Replayed.class, actions.execute(START));
        assertEquals(2, store.only().version());
    }

    @Test
    void ofManyDifferentRequestsAtOnceExactlyOneStartsTheIncident() throws Exception {
        List<Callable<Outcome>> requests = new ArrayList<>();
        for (int request = 0; request < 20; request++) {
            requests.add(() -> actions.execute(command(new Start())));
        }
        long applied = 0;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Outcome> outcome : executor.invokeAll(requests)) {
                applied += outcome.get() instanceof Outcome.Applied ? 1 : 0;
            }
        }
        assertEquals(1, applied);
        assertEquals(2, store.only().version());
    }

    private void interruptWrites(int count) {
        for (int write = 0; write < count; write++) {
            store.beforeNextWrite(() -> changeRelay(LINKED));
        }
    }

    private void changeRelay(Linked relay) {
        store.put(store.only().withRelay(relay));
    }

    private static Command command(IncidentAction action) {
        return new Command(TECHNICIAN, INCIDENT_ID, action, UUID.randomUUID());
    }
}
