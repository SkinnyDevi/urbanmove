package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.VEHICLE;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident.Outcome;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.usecases.incident.ReportIncidentUseCase;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Peticiones idénticas que llegan a la vez a varias instancias. */
class SimultaneousReportsTest extends DynamoScenario {

    private static final int REQUESTS = 20;

    @Test
    void identicalRequestsCreateOneIncidentOneKeyAndOneRelay() throws Exception {
        UUID key = UUID.randomUUID();
        List<Outcome> outcomes = executeAtOnce(reportCommand(IncidentType.WithOrder.BREAKDOWN, key));
        List<Outcome.Reported> reported = outcomes.stream()
                .filter(Outcome.Reported.class::isInstance)
                .map(Outcome.Reported.class::cast)
                .toList();
        assertEquals(1, reported.size());
        Outcome replayed = new Outcome.Replayed(reported.getFirst().incident());
        assertEquals(REQUESTS - 1, Collections.frequency(outcomes, replayed));
        String incidentId = reported.getFirst().incident().report().incidentId().value();
        assertEquals(
                Set.of("INCIDENT#" + incidentId, "RELAY#" + incidentId, "IDEMPOTENCY#" + key),
                table.items().keySet());
    }

    @Test
    void differentRequestsCreateOneIncidentEach() throws Exception {
        List<Callable<Outcome>> requests = new ArrayList<>();
        VehicleCatalog vehicles = catalogThatWaitsForEveryone();
        for (int request = 0; request < REQUESTS; request++) {
            requests.add(() -> newInstance(vehicles)
                    .execute(reportCommand(IncidentType.WithOrder.VANDALISM, UUID.randomUUID())));
        }
        assertEquals(REQUESTS, resultsOf(requests).stream().filter(Outcome.Reported.class::isInstance).count());
        assertEquals(REQUESTS * 3, table.items().size());
        assertEquals(
                Set.of("INCIDENT", "RELAY", "IDEMPOTENCY"),
                table.items().keySet().stream().map(pk -> pk.split("#")[0]).collect(Collectors.toSet()));
    }

    private List<Outcome> executeAtOnce(ReportIncident.Command command) throws Exception {
        VehicleCatalog vehicles = catalogThatWaitsForEveryone();
        return resultsOf(Collections.nCopies(REQUESTS, () -> newInstance(vehicles).execute(command)));
    }

    /** Ninguna petición sigue hasta que todas han comprobado que su clave es nueva. */
    private static VehicleCatalog catalogThatWaitsForEveryone() {
        CyclicBarrier everyoneIsNew = new CyclicBarrier(REQUESTS);
        return vehicleId -> {
            try {
                everyoneIsNew.await(30, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError("Not every request reached the catalog", failure);
            }
            return new VehicleCatalog.VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());
        };
    }

    private ReportIncident newInstance(VehicleCatalog vehicles) {
        return new ReportIncidentUseCase(
                ports.keys(), ports.reader(), ports.writer(), vehicles, clock,
                () -> new IncidentId("inc-" + UUID.randomUUID()));
    }

    private static List<Outcome> resultsOf(List<Callable<Outcome>> requests) throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<Outcome> outcome : executor.invokeAll(requests)) {
                outcomes.add(outcome.get());
            }
        }
        return outcomes;
    }
}
