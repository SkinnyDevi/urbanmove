package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Relé frente a otra instancia, a una acción simultánea y a la caída del proceso. */
class RelayRacesTest extends RelayTestSupport {

    private static final MaintenanceRelay.Linked LINKED =
            new MaintenanceRelay.Linked(new MaintenanceOrderId("mnt-1"), 1);

    @BeforeEach
    void storeAQueuedIncident() {
        store.put(open(new Queued(T0)));
    }

    @Test
    void manyInstancesAtOnceSendTheRelayOnce() throws Exception {
        Callable<List<RelayOutcome>> oneSweep = this::sweep;
        List<RelayOutcome> outcomes = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<List<RelayOutcome>> sweep : executor.invokeAll(Collections.nCopies(20, oneSweep))) {
                outcomes.addAll(sweep.get());
            }
        }
        assertTrue(outcomes.remove(linked(1)));
        assertTrue(outcomes.stream().allMatch(RelayOutcome.Skipped.class::isInstance));
        assertEquals(LINKED, storedRelay());
        assertEquals(1, maintenance.requests().size());
    }

    @Test
    void theInstanceThatLosesTheClaimSkipsTheRelay() {
        store.beforeNextWrite(this::sweepFromAnotherInstance);
        assertEquals(List.of(new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID)), sweep());
        assertEquals(1, maintenance.requests().size());
        assertEquals(LINKED, storedRelay());
    }

    @Test
    void anActionDuringTheCallIsNotLost() {
        maintenance.beforeReplying(() -> perform(new IncidentAction.Start()));
        sweep();
        InProgress started = assertInstanceOf(InProgress.class, store.only());
        assertEquals(LINKED, started.relay());
        assertEquals(ADMIN.userId(), started.assigned().technicianId());
        assertEquals(4, started.version());
    }

    @Test
    void anActionBetweenTheReadAndTheWriteOfTheResultIsNotLost() {
        store.beforeNextWrite(() -> { });
        store.beforeNextWrite(() -> perform(new IncidentAction.Start()));
        assertEquals(List.of(linked(1)), sweep());
        assertEquals(LINKED, assertInstanceOf(InProgress.class, store.only()).relay());
    }

    @Test
    void aCrashAfterThePostLinksTheSameOrderLater() {
        crashDuringTheCall();
        assertEquals(new Sending(1, T0.plus(LEASE), Optional.empty()), storedRelay());
        assertEquals(List.of(), sweep());
        clock.advance(LEASE);
        assertEquals(List.of(linked(2)), sweep());
        assertEquals(1, maintenance.createdOrders());
        assertEquals(maintenance.requests().getFirst(), maintenance.requests().getLast());
    }

    @Test
    void aCrashInTheLastAttemptFailsWithoutAnotherCall() {
        store.put(open(new Sending(4, T0, Optional.empty())));
        crashDuringTheCall();
        clock.advance(LEASE);
        RelayError error = new RelayError("Attempt 5 ended without a recorded reply");
        assertEquals(List.of(new RelayOutcome.Failed(INCIDENT_ID, CORRELATION_ID, 5, error)), sweep());
        assertEquals(new MaintenanceRelay.Failed(5, error), storedRelay());
        assertEquals(1, maintenance.requests().size());
    }

    @Test
    void anExpiredLastAttemptSettledByAnotherInstanceIsSkipped() {
        store.put(open(new Sending(5, T0, Optional.empty())));
        store.beforeNextWrite(this::sweepFromAnotherInstance);
        assertEquals(List.of(new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID)), sweep());
    }

    @Test
    void aLateFailureDoesNotOverwriteTheOrderOfAnotherInstance() {
        maintenance.replyWith(new MaintenanceFailure.Unreachable());
        maintenance.beforeReplying(() -> {
            clock.advance(LEASE);
            sweepFromAnotherInstance();
        });
        DeliveryResult ignored = new DeliveryResult.TransientFailure(ERROR);
        assertEquals(
                List.of(new RelayOutcome.Superseded(INCIDENT_ID, CORRELATION_ID, 1, ignored)), sweep());
        assertEquals(new MaintenanceRelay.Linked(LINKED.orderId(), 2), storedRelay());
    }

    @Test
    void aResultThatCannotBeStoredIsReportedAndSentAgainWithTheSameKey() {
        maintenance.beforeReplying(() -> store.failNextWrites(5));
        DeliveryResult result = new DeliveryResult.OrderObtained(LINKED.orderId());
        assertEquals(
                List.of(new RelayOutcome.NotRecorded(INCIDENT_ID, CORRELATION_ID, 1, result)), sweep());
        clock.advance(LEASE);
        assertEquals(List.of(linked(2)), sweep());
        assertEquals(1, maintenance.createdOrders());
    }

    @Test
    void fourConflictsStoringTheResultAreResolved() {
        maintenance.beforeReplying(() -> store.failNextWrites(4));
        assertEquals(List.of(linked(1)), sweep());
    }

    private void crashDuringTheCall() {
        maintenance.beforeReplying(() -> {
            throw new IllegalStateException("process crashed");
        });
        assertThrows(UnexpectedRelayException.class, this::sweep);
    }

    private static RelayOutcome linked(int attempts) {
        return new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, attempts, LINKED.orderId());
    }
}
