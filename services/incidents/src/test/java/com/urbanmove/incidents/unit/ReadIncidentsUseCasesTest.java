package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static com.urbanmove.incidents.unit.IncidentSamples.report;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import com.urbanmove.incidents.architecture.model.access.caller.ServiceCaller;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.ports.in.incident.GetIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ListIncidents;
import com.urbanmove.incidents.architecture.usecases.incident.GetIncidentUseCase;
import com.urbanmove.incidents.architecture.usecases.incident.ListIncidentsUseCase;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Consulta y listado: cada usuario ve lo suyo y quien atiende incidencias lo ve todo. */
class ReadIncidentsUseCasesTest {

    private static final Caller SERVICE =
            new ServiceCaller(new ServiceId("svc-incidents"), RoleSet.of(Role.ADMIN));
    private static final Open INCIDENT = Open.from(report(WithOrder.BREAKDOWN));
    private static final PageRequest FIRST_PAGE = new PageRequest(new Limit(50), Optional.empty());

    private final InMemoryIncidentStore store = new InMemoryIncidentStore();
    private final GetIncidentUseCase get = new GetIncidentUseCase(store);
    private final ListIncidentsUseCase list = new ListIncidentsUseCase(store);

    @BeforeEach
    void storeOneIncident() {
        store.put(INCIDENT);
    }

    @Test
    void theOwnerAndTheStaffSeeTheIncident() {
        for (Caller caller : List.of(USER, TECHNICIAN, ADMIN)) {
            assertEquals(new GetIncident.Outcome.Found(INCIDENT), get(caller, INCIDENT_ID));
        }
    }

    @Test
    void otherUsersAndServicesDoNotSeeTheIncident() {
        assertEquals(new GetIncident.Outcome.Forbidden(), get(OTHER_USER, INCIDENT_ID));
        assertEquals(new GetIncident.Outcome.Forbidden(), get(SERVICE, INCIDENT_ID));
    }

    @Test
    void anUnknownIncidentIsNotFound() {
        IncidentId unknown = new IncidentId("inc-9999");
        assertEquals(new GetIncident.Outcome.NotFound(unknown), get(USER, unknown));
        assertEquals(new GetIncident.Outcome.Forbidden(), get(SERVICE, unknown));
    }

    @Test
    void usersListOnlyTheirOwnIncidents() {
        assertEquals(listed(INCIDENT), list(USER, Optional.empty()));
        assertEquals(listed(INCIDENT), list(USER, Optional.of(USER.userId())));
        assertEquals(listed(), list(OTHER_USER, Optional.empty()));
        assertEquals(new ListIncidents.Outcome.Forbidden(), list(OTHER_USER, Optional.of(USER.userId())));
    }

    @Test
    void theStaffListsEverythingWithTheRequestedFilter() {
        for (Caller caller : List.of(TECHNICIAN, ADMIN)) {
            assertEquals(listed(INCIDENT), list(caller, Optional.empty()));
            assertEquals(listed(INCIDENT), list(caller, Optional.of(USER.userId())));
            assertEquals(listed(), list(caller, Optional.of(OTHER_USER.userId())));
        }
    }

    @Test
    void servicesCannotList() {
        assertEquals(new ListIncidents.Outcome.Forbidden(), list(SERVICE, Optional.empty()));
    }

    @Test
    void narrowingToTheOwnerKeepsTheOtherFilters() {
        IncidentFilter vandalism = new IncidentFilter(
                Set.of(IncidentFilter.State.OPEN), Optional.of(WithOrder.VANDALISM),
                Optional.of(VEHICLE.vehicleId()), Optional.of(VEHICLE.zoneId()), Optional.empty(),
                Optional.of(TECHNICIAN.userId()));
        assertEquals(
                new IncidentFilter(
                        vandalism.states(), vandalism.type(), vandalism.vehicleId(), vandalism.zoneId(),
                        Optional.of(USER.userId()), vandalism.technicianId()),
                vandalism.reportedBy(USER.userId()));
        assertEquals(listed(), list.execute(new ListIncidents.Query(USER, vandalism, FIRST_PAGE)));
    }

    @Test
    void anUnknownCursorIsReported() {
        PageRequest broken = new PageRequest(new Limit(50), Optional.of("broken"));
        assertEquals(
                new ListIncidents.Outcome.InvalidCursor(),
                list.execute(new ListIncidents.Query(ADMIN, filterBy(Optional.empty()), broken)));
    }

    private GetIncident.Outcome get(Caller caller, IncidentId incidentId) {
        return get.execute(new GetIncident.Query(caller, incidentId));
    }

    private ListIncidents.Outcome list(Caller caller, Optional<UserId> userId) {
        return list.execute(new ListIncidents.Query(caller, filterBy(userId), FIRST_PAGE));
    }

    private static IncidentFilter filterBy(Optional<UserId> userId) {
        return new IncidentFilter(
                Set.of(), Optional.empty(), Optional.empty(), Optional.empty(), userId, Optional.empty());
    }

    private static ListIncidents.Outcome listed(Open... incidents) {
        return new ListIncidents.Outcome.Listed(new IncidentPage(List.of(incidents), Optional.empty()));
    }
}
