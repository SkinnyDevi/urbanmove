package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.human;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.Reject;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.Resolve;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.RetryRelay;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction.Start;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.RejectionReason;
import com.urbanmove.incidents.architecture.model.incident.Resolution;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Command;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Outcome;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Acciones sobre una incidencia: permisos, idempotencia y transiciones ilegales. */
class PerformIncidentActionUseCaseTest {

    private static final UUID KEY = UUID.randomUUID();
    private static final Linked LINKED = new Linked(ORDER_ID, 1);

    private final InMemoryIncidentStore store = new InMemoryIncidentStore();
    private final PerformIncidentActionUseCase actions =
            new PerformIncidentActionUseCase(store, store, store, new MutableClock(T0));

    @Test
    void theTechnicianIsWhoeverStartsTheIncident() {
        store.put(open(LINKED));
        InProgress started = new InProgress(
                open(LINKED).report(), new Assigned(TECHNICIAN.userId(), T0), LINKED, 2);
        assertEquals(new Outcome.Applied(started), perform(TECHNICIAN, new Start()));
        assertEquals(started, store.only());
    }

    @Test
    void anIncidentCanBeStartedAndResolvedWithDifferentKeys() {
        store.put(open(LINKED));
        perform(TECHNICIAN, new Start());
        Outcome outcome = actions.execute(
                new Command(ADMIN, INCIDENT_ID, new Resolve(RESOLUTION), UUID.randomUUID()));
        Resolved resolved = assertInstanceOf(Resolved.class, store.only());
        assertEquals(new Outcome.Applied(resolved), outcome);
        assertEquals(3, resolved.version());
    }

    @Test
    void onlyAnAdministratorRelaunchesAFailedRelay() {
        Incident failed = open(new Failed(5, ERROR));
        store.put(failed);
        assertEquals(new Outcome.Forbidden(), perform(TECHNICIAN, new RetryRelay()));
        assertEquals(failed, store.only());
        assertInstanceOf(Outcome.Applied.class, perform(ADMIN, new RetryRelay()));
        assertEquals(new Relaunched(T0), store.only().relay());
    }

    @Test
    void usersAndServicesCannotActOnIncidents() {
        store.put(open(LINKED));
        Caller service = new Caller.Service(new ServiceId("svc-incidents"), RoleSet.of(Role.ADMIN));
        List<IncidentAction> everyAction =
                List.of(new Start(), new Resolve(RESOLUTION), new Reject(REASON), new RetryRelay());
        for (IncidentAction action : everyAction) {
            assertEquals(new Outcome.Forbidden(), perform(USER, action));
            assertEquals(new Outcome.Forbidden(), perform(service, action));
        }
        assertEquals(open(LINKED), store.only());
    }

    @Test
    void repeatingAnActionReturnsTheCurrentIncident() {
        store.put(open(LINKED));
        perform(TECHNICIAN, new Start());
        actions.execute(new Command(ADMIN, INCIDENT_ID, new Resolve(RESOLUTION), UUID.randomUUID()));
        Incident resolved = store.only();
        assertEquals(new Outcome.Replayed(resolved), perform(TECHNICIAN, new Start()));
        assertEquals(resolved, store.only());
    }

    @Test
    void theKeyCannotBeReusedWithAnotherActionOrResolution() {
        store.put(inProgress(LINKED));
        perform(TECHNICIAN, new Resolve(RESOLUTION));
        Outcome reused = new Outcome.IdempotencyKeyReused();
        assertEquals(reused, perform(TECHNICIAN, new Resolve(new Resolution("Something else."))));
        assertEquals(reused, perform(TECHNICIAN, new Start()));
    }

    @Test
    void theKeyCannotBeReusedWithAnotherRejectionReason() {
        store.put(open(LINKED));
        assertInstanceOf(Outcome.Applied.class, perform(TECHNICIAN, new Reject(REASON)));
        assertEquals(
                new Outcome.IdempotencyKeyReused(),
                perform(TECHNICIAN, new Reject(new RejectionReason("False alarm."))));
    }

    @ParameterizedTest
    @MethodSource
    void theKeyOfEveryActionIsTiedToItsUserAndIncident(IncidentAction action, Incident before) {
        store.put(before);
        assertInstanceOf(Outcome.Applied.class, perform(ADMIN, action));
        Outcome reused = new Outcome.IdempotencyKeyReused();
        assertEquals(reused, perform(human("usr-0002", Role.ADMIN), action));
        assertEquals(reused, actions.execute(new Command(ADMIN, new IncidentId("inc-0090"), action, KEY)));
    }

    private static Stream<Arguments> theKeyOfEveryActionIsTiedToItsUserAndIncident() {
        return Stream.of(
                Arguments.of(new Start(), open(LINKED)),
                Arguments.of(new Resolve(RESOLUTION), inProgress(LINKED)),
                Arguments.of(new Reject(REASON), open(LINKED)),
                Arguments.of(new RetryRelay(), open(new Failed(5, ERROR))));
    }

    @Test
    void anIllegalActionReportsTheCurrentIncidentAndSpendsNoKey() {
        store.put(open(LINKED));
        ActionRejection rejection =
                new ActionRejection(new Resolve(RESOLUTION), ActionRejection.Cause.INCIDENT_STATE);
        assertEquals(
                new Outcome.InvalidTransition(open(LINKED), rejection),
                perform(TECHNICIAN, new Resolve(RESOLUTION)));
        assertInstanceOf(Outcome.Applied.class, perform(TECHNICIAN, new Start()));
    }

    @Test
    void anUnknownIncidentIsNotFound() {
        assertEquals(new Outcome.NotFound(INCIDENT_ID), perform(TECHNICIAN, new Start()));
    }

    private Outcome perform(Caller caller, IncidentAction action) {
        return actions.execute(new Command(caller, INCIDENT_ID, action, KEY));
    }

    /** Acciones que chocan con otra escritura sobre la misma incidencia. */
    @Nested
    class SimultaneousActions {

        private static final Command START = command(new Start());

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
}
