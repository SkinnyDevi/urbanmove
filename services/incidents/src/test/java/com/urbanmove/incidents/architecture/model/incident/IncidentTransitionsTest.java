package com.urbanmove.incidents.architecture.model.incident;

import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.assigned;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static com.urbanmove.incidents.IncidentSamples.rejected;
import static com.urbanmove.incidents.IncidentSamples.report;
import static com.urbanmove.incidents.IncidentSamples.resolved;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.TransitionResult;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection.Cause;
import com.urbanmove.incidents.architecture.model.relay.Failed;
import com.urbanmove.incidents.architecture.model.relay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.Queued;
import com.urbanmove.incidents.architecture.model.relay.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Sending;
import com.urbanmove.incidents.architecture.model.relay.Waiting;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Datos exactos que deja cada transición de la incidencia. */
class IncidentTransitionsTest {

    private static final Linked LINKED = new Linked(ORDER_ID, 1);
    private static final Instant NOW = T0.plusSeconds(600);

    @ParameterizedTest
    @EnumSource(IncidentType.WithOrder.class)
    void aNewIncidentThatNeedsAnOrderStartsQueued(IncidentType.WithOrder type) {
        assertEquals(new Open(report(type), new Queued(T0), 1), Open.from(report(type)));
    }

    @Test
    void aMissingVehicleStartsWithoutRelay() {
        IncidentReport report = report(IncidentType.WithoutOrder.MISSING_VEHICLE);
        assertEquals(new Open(report, new NotApplicable(), 1), Open.from(report));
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
                new Rejected(report, new Unassigned(), REASON, NOW, LINKED, 2), open(LINKED).reject(REASON, NOW));
        assertTransition(
                new Rejected(report, assigned(), REASON, NOW, LINKED, 3), inProgress(LINKED).reject(REASON, NOW));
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

    @ParameterizedTest
    @MethodSource("relaysThatHaveNotFailed")
    void onlyAFailedRelayCanBeRelaunched(MaintenanceRelay relay) {
        ActionRejection rejection = new ActionRejection(new IncidentAction.RetryRelay(), Cause.RELAY_STATE);
        assertEquals(new TransitionResult.Rejected<>(rejection), open(relay).retryRelay(NOW));
        assertEquals(new TransitionResult.Rejected<>(rejection), inProgress(relay).retryRelay(NOW));
    }

    @ParameterizedTest
    @MethodSource("relaysOfClosedIncidentsThatHaveNotFailed")
    void aClosedIncidentIsTheReasonEvenIfTheRelayHasNotFailed(MaintenanceRelay relay) {
        ActionRejection rejection = new ActionRejection(new IncidentAction.RetryRelay(), Cause.INCIDENT_STATE);
        assertEquals(new TransitionResult.Rejected<>(rejection), resolved(relay).retryRelay(NOW));
        assertEquals(new TransitionResult.Rejected<>(rejection), rejected(relay).retryRelay(NOW));
    }

    @Test
    void aRelayChangeKeepsTheRestOfTheIncidentInEveryState() {
        Failed failed = new Failed(5, ERROR);
        IncidentReport report = open(failed).report();
        assertEquals(new Open(report, LINKED, 2), open(failed).withRelay(LINKED));
        assertEquals(new InProgress(report, assigned(), LINKED, 3), inProgress(failed).withRelay(LINKED));
        assertEquals(
                new Resolved(report, assigned(), RESOLUTION, T0.plusSeconds(120), LINKED, 4),
                resolved(failed).withRelay(LINKED));
        assertEquals(
                new Rejected(report, new Unassigned(), REASON, T0.plusSeconds(120), LINKED, 3),
                rejected(failed).withRelay(LINKED));
    }

    private static Stream<MaintenanceRelay> relaysThatHaveNotFailed() {
        return Stream.concat(Stream.of(new Queued(T0)), relaysAlreadySent());
    }

    private static Stream<MaintenanceRelay> relaysOfClosedIncidentsThatHaveNotFailed() {
        return Stream.concat(Stream.of(new NotApplicable()), relaysAlreadySent());
    }

    private static Stream<MaintenanceRelay> relaysAlreadySent() {
        return Stream.of(
                new Sending(1, T0, Optional.empty()),
                new Waiting(1, ERROR, T0),
                new Relaunched(T0),
                LINKED);
    }

    private static void assertTransition(Incident expected, TransitionResult<Incident, ActionRejection> actual) {
        assertEquals(new TransitionResult.Transitioned<>(expected), actual);
    }
}
