package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.IncidentSamples.ERROR;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.IncidentSamples.REASON;
import static com.urbanmove.incidents.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.USER;
import static com.urbanmove.incidents.IncidentSamples.human;
import static com.urbanmove.incidents.IncidentSamples.inProgress;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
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
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Command;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction.Outcome;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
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
}
