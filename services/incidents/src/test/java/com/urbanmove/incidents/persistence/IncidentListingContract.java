package com.urbanmove.incidents.persistence;

import static com.urbanmove.incidents.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.IncidentSamples.USER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter.State;
import com.urbanmove.incidents.architecture.model.incident.IncidentPage;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.PageLimit;
import com.urbanmove.incidents.architecture.model.incident.PageRequest;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader.ListResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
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
        IncidentType missing = IncidentType.WithoutOrder.MISSING_VEHICLE;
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
        PageRequest page = new PageRequest(new PageLimit(1), Optional.of(cursor));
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
        PageRequest request = new PageRequest(new PageLimit(limit), cursor);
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
}
