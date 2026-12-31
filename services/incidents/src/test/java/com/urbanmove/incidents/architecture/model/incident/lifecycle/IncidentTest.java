package com.urbanmove.incidents.architecture.model.incident.lifecycle;

import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.assigned;
import static com.urbanmove.incidents.unit.IncidentSamples.inProgress;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static com.urbanmove.incidents.unit.IncidentSamples.rejected;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static com.urbanmove.incidents.unit.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.TransitionTable;
import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.action.RejectAction;
import com.urbanmove.incidents.architecture.model.incident.action.ResolveAction;
import com.urbanmove.incidents.architecture.model.incident.action.RetryRelayAction;
import com.urbanmove.incidents.architecture.model.incident.action.StartAction;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.ActionRejection.Cause;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Queued;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Waiting;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Estados de la incidencia: matriz de acciones, datos exactos de cada transición y estados ilegales. */
class IncidentTest {

    /** El relé está fallido en todos los estados para que se pueda relanzar. */
    private static final TransitionTable TABLE = TransitionTable.parse("""
                        StartAction  ResolveAction  RejectAction  RetryRelayAction
            Open        InProgress   -              Rejected      Open
            InProgress  -            Resolved       Rejected      InProgress
            Resolved    -            -              -             -
            Rejected    -            -              -             -
            """);
    private static final Instant NOW = T0.plusSeconds(600);
    private static final Failed FAILED = new Failed(5, ERROR);
    private static final Linked LINKED = new Linked(ORDER_ID, 1);
    private static final NotApplicable NONE = new NotApplicable();

    private static final Map<String, Incident> STATES =
            byName(open(FAILED), inProgress(FAILED), resolved(FAILED), rejected(FAILED));
    private static final Map<String, IncidentAction> ACTIONS = byName(
            new StartAction(),
            new ResolveAction(RESOLUTION),
            new RejectAction(REASON),
            new RetryRelayAction());

    private static final IncidentReport BREAKDOWN = report(WithOrder.BREAKDOWN);
    private static final IncidentReport MISSING = report(WithoutOrder.MISSING_VEHICLE);
    private static final Instant BEFORE_REPORT = T0.minusMillis(1);
    private static final Instant BEFORE_START = assigned().startedAt().minusMillis(1);
    private static final Assigned EARLY = new Assigned(TECHNICIAN.userId(), BEFORE_REPORT);

    @Test
    void theTableCoversEveryStateAndAction() {
        assertEquals(TransitionTable.concreteTypes(Incident.class), new TreeSet<>(TABLE.states()));
        assertEquals(TransitionTable.concreteTypes(IncidentAction.class), new TreeSet<>(TABLE.operations()));
    }

    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @MethodSource("cells")
    @DisplayName("Estado de la incidencia y acción")
    void everyActionInEveryState(String state, String actionName, String expected) {
        Incident before = STATES.get(state);
        IncidentAction action = ACTIONS.get(actionName);
        TransitionResult<Incident, ActionRejection> result =
                before.perform(action, TECHNICIAN.userId(), NOW);
        if (expected.equals("-")) {
            assertEquals(
                    new TransitionResult.Rejected<>(new ActionRejection(action, Cause.INCIDENT_STATE)), result);
            return;
        }
        Incident after = (Incident) assertInstanceOf(TransitionResult.Transitioned.class, result).value();
        assertEquals(expected, after.getClass().getSimpleName());
        assertEquals(before.version() + 1, after.version());
        assertEquals(before.report(), after.report());
    }

    private static Stream<Arguments> cells() {
        return TABLE.cells();
    }

    @SafeVarargs
    private static <T> Map<String, T> byName(T... samples) {
        return Stream.of(samples)
                .collect(Collectors.toMap(sample -> sample.getClass().getSimpleName(), Function.identity()));
    }

    @ParameterizedTest
    @EnumSource(WithOrder.class)
    void aNewIncidentThatNeedsAnOrderStartsQueued(WithOrder type) {
        assertEquals(new Open(report(type), new Queued(T0), 1), Open.from(report(type)));
    }

    @Test
    void aMissingVehicleStartsWithoutRelay() {
        assertEquals(new Open(MISSING, NONE, 1), Open.from(MISSING));
    }

    @Test
    void startAssignsTheTechnician() {
        Open open = open(LINKED);
        Assigned assigned = new Assigned(TECHNICIAN.userId(), NOW);
        assertTransition(
                new InProgress(open.report(), assigned, LINKED, 2), open.start(TECHNICIAN.userId(), NOW));
    }

    @Test
    void resolveKeepsTheTechnician() {
        InProgress inProgress = inProgress(LINKED);
        assertTransition(
                new Resolved(inProgress.report(), assigned(), RESOLUTION, NOW, LINKED, 3),
                inProgress.resolve(RESOLUTION, NOW));
    }

    @Test
    void rejectRecordsWhetherSomeoneWasHandlingIt() {
        IncidentReport report = open(LINKED).report();
        assertTransition(
                new Rejected(report, new Unassigned(), REASON, NOW, LINKED, 2),
                open(LINKED).reject(REASON, NOW));
        assertTransition(
                new Rejected(report, assigned(), REASON, NOW, LINKED, 3),
                inProgress(LINKED).reject(REASON, NOW));
    }

    @Test
    void aClockThatRunsBehindNeverMovesTheIncidentBackInTime() {
        Instant beforeReport = T0.minusSeconds(5);
        IncidentReport report = open(LINKED).report();
        assertTransition(
                new InProgress(report, new Assigned(TECHNICIAN.userId(), T0), LINKED, 2),
                open(LINKED).start(TECHNICIAN.userId(), beforeReport));
        assertTransition(
                new Resolved(report, assigned(), RESOLUTION, assigned().startedAt(), LINKED, 3),
                inProgress(LINKED).resolve(RESOLUTION, beforeReport));
        assertTransition(
                new Rejected(report, new Unassigned(), REASON, T0, LINKED, 2),
                open(LINKED).reject(REASON, beforeReport));
    }

    private static void assertTransition(Incident expected, TransitionResult<Incident, ActionRejection> actual) {
        assertEquals(new TransitionResult.Transitioned<>(expected), actual);
    }

    @ParameterizedTest
    @MethodSource("relaysThatHaveNotFailed")
    void onlyAFailedRelayCanBeRelaunched(MaintenanceRelay relay) {
        ActionRejection rejection = new ActionRejection(new RetryRelayAction(), Cause.RELAY_STATE);
        assertEquals(new TransitionResult.Rejected<>(rejection), open(relay).retryRelay(NOW));
        assertEquals(new TransitionResult.Rejected<>(rejection), inProgress(relay).retryRelay(NOW));
    }

    @ParameterizedTest
    @MethodSource("relaysOfClosedIncidentsThatHaveNotFailed")
    void aClosedIncidentIsTheReasonEvenIfTheRelayHasNotFailed(MaintenanceRelay relay) {
        ActionRejection rejection = new ActionRejection(new RetryRelayAction(), Cause.INCIDENT_STATE);
        assertEquals(new TransitionResult.Rejected<>(rejection), resolved(relay).retryRelay(NOW));
        assertEquals(new TransitionResult.Rejected<>(rejection), rejected(relay).retryRelay(NOW));
    }

    private static Stream<MaintenanceRelay> relaysThatHaveNotFailed() {
        return Stream.concat(Stream.of(new Queued(T0)), relaysAlreadySent());
    }

    private static Stream<MaintenanceRelay> relaysOfClosedIncidentsThatHaveNotFailed() {
        return Stream.concat(Stream.of(NONE), relaysAlreadySent());
    }

    private static Stream<MaintenanceRelay> relaysAlreadySent() {
        return Stream.of(
                new Sending(1, T0, Optional.empty()),
                new Waiting(1, ERROR, T0),
                new Relaunched(T0),
                LINKED);
    }

    @Test
    void aRelayChangeKeepsTheRestOfTheIncidentInEveryState() {
        IncidentReport report = open(FAILED).report();
        assertEquals(new Open(report, LINKED, 2), open(FAILED).withRelay(LINKED));
        assertEquals(new InProgress(report, assigned(), LINKED, 3), inProgress(FAILED).withRelay(LINKED));
        assertEquals(
                new Resolved(report, assigned(), RESOLUTION, T0.plusSeconds(120), LINKED, 4),
                resolved(FAILED).withRelay(LINKED));
        assertEquals(
                new Rejected(report, new Unassigned(), REASON, T0.plusSeconds(120), LINKED, 3),
                rejected(FAILED).withRelay(LINKED));
    }

    @ParameterizedTest
    @MethodSource
    void versionsStartAtOne(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> versionsStartAtOne() {
        return Stream.of(
                () -> new Open(BREAKDOWN, LINKED, 0),
                () -> new InProgress(BREAKDOWN, assigned(), LINKED, 0),
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), LINKED, 0),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, LINKED, 0));
    }

    @ParameterizedTest
    @MethodSource
    void datesNeverGoBack(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> datesNeverGoBack() {
        return Stream.of(
                () -> new InProgress(BREAKDOWN, EARLY, LINKED, 1),
                () -> new Resolved(BREAKDOWN, EARLY, RESOLUTION, T0, LINKED, 1),
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, BEFORE_START, LINKED, 1),
                () -> new Rejected(BREAKDOWN, EARLY, REASON, T0, LINKED, 1),
                () -> new Rejected(BREAKDOWN, assigned(), REASON, BEFORE_START, LINKED, 1),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, BEFORE_REPORT, LINKED, 1));
    }

    @ParameterizedTest
    @MethodSource
    void theRelayMatchesTheIncidentType(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> theRelayMatchesTheIncidentType() {
        return Stream.of(
                () -> new Open(BREAKDOWN, NONE, 1),
                () -> new InProgress(BREAKDOWN, assigned(), NONE, 1),
                () -> new Open(MISSING, LINKED, 1),
                () -> new InProgress(MISSING, assigned(), LINKED, 1),
                () -> new Resolved(MISSING, assigned(), RESOLUTION, assigned().startedAt(), LINKED, 1),
                () -> new Rejected(MISSING, new Unassigned(), REASON, T0, LINKED, 1));
    }

    @ParameterizedTest
    @MethodSource
    void aClosedIncidentNeverHasARelayThatWasNeverSent(Executable creation) {
        assertThrows(IllegalArgumentException.class, creation);
    }

    private static Stream<Executable> aClosedIncidentNeverHasARelayThatWasNeverSent() {
        Queued queued = new Queued(T0);
        return Stream.of(
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), queued, 1),
                () -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, queued, 1),
                () -> resolved(LINKED).withRelay(queued),
                () -> rejected(LINKED).withRelay(queued));
    }

    @Test
    void aClosedIncidentMayHaveItsRelayCancelled() {
        assertDoesNotThrow(() -> new Rejected(BREAKDOWN, new Unassigned(), REASON, T0, NONE, 1));
        assertDoesNotThrow(
                () -> new Resolved(BREAKDOWN, assigned(), RESOLUTION, assigned().startedAt(), NONE, 1));
    }
}
