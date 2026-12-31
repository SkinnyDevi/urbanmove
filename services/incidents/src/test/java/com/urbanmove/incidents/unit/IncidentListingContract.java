package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.model.incident.PageRequest.Limit;
import com.urbanmove.incidents.architecture.model.incident.handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.InProgress;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Resolved;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader.ListResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Comportamiento que todo listado de incidencias debe cumplir. */
public abstract class IncidentListingContract {

    private static final Optional<String> FIRST = Optional.empty();

    protected final PersistencePorts ports = newPorts();

    protected abstract PersistencePorts newPorts();

    @Test
    void theNewestComeFirstAndTheIdBreaksTiesWithinAMillisecond() {
        Incident oldest = seed(ListedIncident.at("inc-9", T0).open());
        Incident lowerId = seed(ListedIncident.at("inc-2", T0.plusMillis(1).plusNanos(900)).open());
        Incident higherId = seed(ListedIncident.at("inc-3", T0.plusMillis(1)).open());
        Incident newest = seed(ListedIncident.at("inc-1", T0.plusMillis(2)).open());
        assertEquals(List.of(newest, higherId, lowerId, oldest), page(Filters.NONE, 10, FIRST).items());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 7, 8, 9, 200})
    void thePagesContainEveryIncidentOnce(int limit) {
        List<Incident> newestFirst = seedTwiceEach(State.values());
        assertEquals(newestFirst, allPages(Filters.NONE, limit));
        assertEquals(newestFirst, allPages(Filters.NONE.reportedBy(USER.userId()), limit));
    }

    @Test
    void severalStatesAreMixedByDate() {
        List<Incident> closed = seedTwiceEach(State.RESOLVED, State.REJECTED);
        seed(ListedIncident.at("inc-open", T0.plusMillis(1)).open());
        seed(ListedIncident.at("inc-started", T0.plusMillis(2)).as(State.IN_PROGRESS));
        IncidentFilter filter = Filters.states(State.REJECTED, State.RESOLVED);
        assertEquals(closed, allPages(filter, 1));
        assertEquals(closed, allPages(filter.reportedBy(USER.userId()), 3));
    }

    @Test
    void theNextCursorAppearsOnlyIfAnotherIncidentMatches() {
        seed(ListedIncident.at("inc-1", T0).on("veh-2").open());
        seed(ListedIncident.at("inc-2", T0.plusMillis(1)).open());
        assertTrue(page(Filters.NONE, 1, FIRST).nextCursor().isPresent());
        assertEquals(Optional.empty(), page(Filters.NONE, 2, FIRST).nextCursor());
        assertEquals(Optional.empty(), page(Filters.vehicle("veh-1"), 1, FIRST).nextCursor());
    }

    @Test
    void eachFilterKeepsOnlyItsIncidents() {
        seed(ListedIncident.at("inc-1", T0).open());
        Incident onVehicle = seed(ListedIncident.at("inc-2", T0).on("veh-2").open());
        Incident inZone = seed(ListedIncident.at("inc-3", T0).in("vegueta").open());
        IncidentType missing = WithoutOrder.MISSING_VEHICLE;
        Incident ofType = seed(ListedIncident.at("inc-4", T0).of(missing).open());
        Incident byReporter = seed(ListedIncident.at("inc-5", T0).by(OTHER_USER.userId()).open());
        Incident attended = seed(ListedIncident.at("inc-6", T0).as(State.RESOLVED));
        assertEquals(List.of(onVehicle), allPages(Filters.vehicle("veh-2"), 1));
        assertEquals(List.of(inZone), allPages(Filters.zone("vegueta"), 1));
        assertEquals(List.of(ofType), allPages(Filters.type(missing), 1));
        assertEquals(List.of(byReporter), allPages(Filters.NONE.reportedBy(OTHER_USER.userId()), 1));
        assertEquals(List.of(attended), allPages(Filters.technician(TECHNICIAN.userId()), 1));
        assertEquals(List.of(attended), allPages(Filters.states(State.RESOLVED), 1));
        assertEquals(List.of(), allPages(Filters.vehicle("veh-2").reportedBy(OTHER_USER.userId()), 1));
    }

    @ParameterizedTest
    @ValueSource(ints = {2_043, 2_044, 100_000})
    void aUserIdOfAnyLengthJustHasNoIncidents(int length) {
        seed(ListedIncident.at("inc-1", T0).open());
        IncidentFilter filter = Filters.NONE.reportedBy(new UserId("usr-" + "a".repeat(length - 4)));
        assertEquals(new IncidentPage(List.of(), Optional.empty()), page(filter, 1, FIRST));
    }

    @Test
    void anIncidentThatChangesBetweenPagesIsNotRepeated() {
        Incident older = seed(ListedIncident.at("inc-1", T0).open());
        ListedIncident changing = ListedIncident.at("inc-2", T0.plusMillis(1));
        seed(changing.open());
        Optional<String> next = page(Filters.NONE, 1, FIRST).nextCursor();
        ports.queue().save(changing.as(State.IN_PROGRESS), 1);
        assertEquals(new IncidentPage(List.of(older), Optional.empty()), page(Filters.NONE, 1, next));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "broken", "%%%", "aW5jLTE"})
    void aCursorThatWasNotIssuedIsInvalid(String cursor) {
        seed(ListedIncident.at("inc-1", T0).open());
        PageRequest page = new PageRequest(new Limit(1), Optional.of(cursor));
        assertEquals(new ListResult.InvalidCursor(), ports.reader().list(Filters.NONE, page));
    }

    protected Incident seed(Incident incident) {
        ports.seed(incident);
        return incident;
    }

    protected List<Incident> allPages(IncidentFilter filter, int limit) {
        IncidentPage page = page(filter, limit, FIRST);
        List<Incident> all = new ArrayList<>(page.items());
        while (page.nextCursor().isPresent()) {
            assertEquals(limit, page.items().size());
            page = page(filter, limit, page.nextCursor());
            assertTrue(Collections.disjoint(all, page.items()), "A page repeats incidents of the previous ones");
            all.addAll(page.items());
        }
        return all;
    }

    private IncidentPage page(IncidentFilter filter, int limit, Optional<String> cursor) {
        PageRequest request = new PageRequest(new Limit(limit), cursor);
        return assertInstanceOf(ListResult.Listed.class, ports.reader().list(filter, request)).page();
    }

    /** Dos incidencias de cada estado, alternando los estados en el tiempo; devuelve las más recientes primero. */
    private List<Incident> seedTwiceEach(State... states) {
        List<Incident> newestFirst = new ArrayList<>();
        for (int position = 0; position < states.length * 2; position++) {
            ListedIncident incident = ListedIncident.at("inc-" + position, T0.plusMillis(position));
            newestFirst.addFirst(seed(incident.as(states[position % states.length])));
        }
        return newestFirst;
    }

    /** Datos de una incidencia que importan en los listados. */
    public record ListedIncident(
            String id, Instant reportedAt, UserId userId, IncidentType type, String vehicleId, String zoneId) {

        public static ListedIncident at(String id, Instant reportedAt) {
            return new ListedIncident(
                    id, reportedAt, USER.userId(), WithOrder.BREAKDOWN, "veh-1", "tafira");
        }

        public ListedIncident by(UserId newUserId) {
            return new ListedIncident(id, reportedAt, newUserId, type, vehicleId, zoneId);
        }

        public ListedIncident of(IncidentType newType) {
            return new ListedIncident(id, reportedAt, userId, newType, vehicleId, zoneId);
        }

        public ListedIncident on(String newVehicleId) {
            return new ListedIncident(id, reportedAt, userId, type, newVehicleId, zoneId);
        }

        public ListedIncident in(String newZoneId) {
            return new ListedIncident(id, reportedAt, userId, type, vehicleId, newZoneId);
        }

        public Incident open() {
            return Open.from(report());
        }

        /** La incidencia en el estado indicado, atendida por el técnico de ejemplo salvo si se rechaza sin atender. */
        public Incident as(State state) {
            Assigned assigned = new Assigned(TECHNICIAN.userId(), reportedAt);
            Linked relay = new Linked(ORDER_ID, 1);
            return switch (state) {
                case OPEN -> open();
                case IN_PROGRESS -> new InProgress(report(), assigned, relay, 2);
                case RESOLVED -> new Resolved(report(), assigned, RESOLUTION, reportedAt, relay, 3);
                case REJECTED -> new Rejected(report(), new Unassigned(), REASON, reportedAt, relay, 2);
            };
        }

        private IncidentReport report() {
            return new IncidentReport(
                    new IncidentId(id),
                    new ReportedVehicle(new VehicleId(vehicleId), VehicleType.BIKE, new ZoneId(zoneId)),
                    userId,
                    type,
                    new IncidentDescription("Broken."),
                    Optional.empty(),
                    reportedAt,
                    CORRELATION_ID);
        }
    }

    /** Filtros de listado con una sola condición. */
    public interface Filters {

        IncidentFilter NONE = states();

        static IncidentFilter states(State... states) {
            return new IncidentFilter(
                    Set.of(states), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty());
        }

        static IncidentFilter type(IncidentType type) {
            return new IncidentFilter(
                    Set.of(), Optional.of(type), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty());
        }

        static IncidentFilter vehicle(String vehicleId) {
            return new IncidentFilter(
                    Set.of(), Optional.empty(), Optional.of(new VehicleId(vehicleId)), Optional.empty(),
                    Optional.empty(), Optional.empty());
        }

        static IncidentFilter zone(String zoneId) {
            return new IncidentFilter(
                    Set.of(), Optional.empty(), Optional.empty(), Optional.of(new ZoneId(zoneId)), Optional.empty(),
                    Optional.empty());
        }

        static IncidentFilter technician(UserId technicianId) {
            return new IncidentFilter(
                    Set.of(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(technicianId));
        }
    }
}
