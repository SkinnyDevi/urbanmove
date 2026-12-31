package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.InProgress;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Resolved;
import com.urbanmove.incidents.architecture.model.relay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** El relé frente a todo lo que puede ocurrir a la vez que él. */
class RelayRacesTest extends RelayTestSupport {

    /** Relé frente a otra instancia, a una acción simultánea y a la caída del proceso. */
    @Nested
    class SimultaneousChanges {

        private static final Linked LINKED =
                new Linked(new MaintenanceOrderId("mnt-1"), 1);

        @BeforeEach
        void storeAQueuedIncident() {
            store.put(open(new Queued(T0)));
        }

        @Test
        void manyInstancesAtOnceSendTheRelayOnce() throws Exception {
            Callable<List<RelayOutcome>> oneSweep = RelayRacesTest.this::sweep;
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
            store.beforeNextWrite(RelayRacesTest.this::sweepFromAnotherInstance);
            assertEquals(List.of(new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID)), sweep());
            assertEquals(1, maintenance.requests().size());
            assertEquals(LINKED, storedRelay());
        }

        @Test
        void anActionDuringTheCallIsNotLost() {
            maintenance.beforeReplying(() -> perform(new StartAction()));
            sweep();
            InProgress started = assertInstanceOf(InProgress.class, store.only());
            assertEquals(LINKED, started.relay());
            assertEquals(ADMIN.userId(), started.assigned().technicianId());
            assertEquals(4, started.version());
        }

        @Test
        void anActionBetweenTheReadAndTheWriteOfTheResultIsNotLost() {
            store.beforeNextWrite(() -> { });
            store.beforeNextWrite(() -> perform(new StartAction()));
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
            assertEquals(new Failed(5, error), storedRelay());
            assertEquals(1, maintenance.requests().size());
        }

        @Test
        void anExpiredLastAttemptSettledByAnotherInstanceIsSkipped() {
            store.put(open(new Sending(5, T0, Optional.empty())));
            store.beforeNextWrite(RelayRacesTest.this::sweepFromAnotherInstance);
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
            assertEquals(new Linked(LINKED.orderId(), 2), storedRelay());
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
            assertThrows(UnexpectedRelayException.class, RelayRacesTest.this::sweep);
        }

        private static RelayOutcome linked(int attempts) {
            return new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, attempts, LINKED.orderId());
        }
    }

    /** Cierre de la incidencia según si su relé se ha enviado alguna vez. */
    @Nested
    class ClosingWithPendingRelay {

        private static final IncidentAction REJECT = new RejectAction(REASON);
        private static final IncidentAction RESOLVE = new ResolveAction(RESOLUTION);
        private static final MaintenanceOrderId FIRST_ORDER = new MaintenanceOrderId("mnt-1");

        @Test
        void aRelayThatWasNeverSentIsCancelled() {
            store.put(open(new Queued(T0)));
            assertEquals(new NotApplicable(), assertInstanceOf(Rejected.class, perform(REJECT)).relay());
            store.put(inProgress(new Queued(T0)));
            assertEquals(new NotApplicable(), assertInstanceOf(Resolved.class, perform(RESOLVE)).relay());
            assertEquals(List.of(), sweep());
            assertEquals(0, maintenance.requests().size());
        }

        @Test
        void aRelayThatWasSentContinuesUntilItIsLinked() {
            store.put(inProgress(new Queued(T0)));
            maintenance.replyWith(new MaintenanceFailure.ServerFailure());
            sweep();
            assertInstanceOf(Waiting.class, perform(RESOLVE).relay());
            clock.advance(Duration.ofSeconds(30));
            sweep();
            Resolved resolved = assertInstanceOf(Resolved.class, store.only());
            assertEquals(new Linked(FIRST_ORDER, 2), resolved.relay());
            assertEquals(RESOLUTION, resolved.resolution());
        }

        @Test
        void aRelayThatWasSentContinuesUntilItFails() {
            store.put(open(new Waiting(4, ERROR, T0)));
            perform(REJECT);
            maintenance.replyWith(new MaintenanceFailure.Unreachable());
            sweep();
            assertEquals(new Failed(5, ERROR), assertInstanceOf(Rejected.class, store.only()).relay());
        }

        @Test
        void aRelaunchedRelayContinuesEvenWithZeroAttempts() {
            store.put(open(new Failed(5, ERROR)));
            perform(new RetryRelayAction());
            assertEquals(new Relaunched(T0), perform(REJECT).relay());
            sweep();
            assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, store.only()).relay());
        }

        @Test
        void closingWhileTheRelayIsBeingSentKeepsTheOrder() {
            store.put(open(new Queued(T0)));
            maintenance.beforeReplying(() -> perform(REJECT));
            sweep();
            assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, store.only()).relay());
        }

        @Test
        void closingJustBeforeTheClaimPreventsTheCall() {
            store.put(open(new Queued(T0)));
            store.beforeNextWrite(() -> perform(REJECT));
            sweep();
            assertEquals(new NotApplicable(), storedRelay());
            assertEquals(0, maintenance.requests().size());
        }

        @Test
        void closingJustAfterTheClaimDoesNotCancelTheRelay() {
            store.put(open(new Queued(T0)));
            store.beforeNextWrite(RelayRacesTest.this::sweep);
            assertEquals(new Linked(FIRST_ORDER, 1), assertInstanceOf(Rejected.class, perform(REJECT)).relay());
        }
    }
}
