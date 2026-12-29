package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static com.urbanmove.incidents.unit.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident.Outcome;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.architecture.usecases.incident.ReportIncidentUseCase;
import com.urbanmove.incidents.unit.Rivals;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Varias instancias, un técnico y caídas del proceso a la vez, sobre DynamoDB. */
class DynamoRacesTest extends DynamoScenario {

    /** El relé frente a otras instancias, a un técnico y a la caída del proceso, sobre DynamoDB. */
    @Nested
    class RelayRaces {

        private static final int INSTANCES = 12;
        private static final MaintenanceRelay.Linked LINKED =
                new MaintenanceRelay.Linked(new MaintenanceOrderId("mnt-1"), 1);
        private static final RelayOutcome RELAYED =
                new RelayOutcome.Linked(INCIDENT_ID, CORRELATION_ID, 1, LINKED.orderId());

        private final Rivals rivals = new Rivals();
        private final InterruptedWrites interrupted = new InterruptedWrites(ports, rivals);

        @Test
        void manyInstancesAtOnceCallMaintenanceOncePerRelay() throws Exception {
            List<IncidentId> ids = List.of(new IncidentId("inc-1"), new IncidentId("inc-2"), new IncidentId("inc-3"));
            ids.forEach(id -> ports.seed(open(id, new Queued(clock.instant()))));
            SynchronizedSweeps queue = new SynchronizedSweeps(ports.queue(), new CyclicBarrier(INSTANCES));
            Callable<List<RelayOutcome>> instance = () -> sweep(queue);
            List<RelayOutcome> outcomes = new ArrayList<>();
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (Future<List<RelayOutcome>> sweep : executor.invokeAll(Collections.nCopies(INSTANCES, instance))) {
                    outcomes.addAll(sweep.get());
                }
            }
            assertEquals(ids.size() * INSTANCES, outcomes.size());
            assertEquals(ids.size(), outcomes.stream().filter(RelayOutcome.Linked.class::isInstance).count());
            assertEquals(ids.size(), maintenance.requests().size());
            assertEquals(ids.size(), maintenance.createdOrders());
            ids.forEach(id -> assertInstanceOf(MaintenanceRelay.Linked.class, ports.stored(id).relay()));
        }

        @Test
        void anActionBeforeTheRelayStoresItsResultIsNotLost() {
            report(IncidentType.WithOrder.BREAKDOWN);
            rivals.add(() -> { });
            rivals.add(() -> perform(new IncidentAction.Start()));
            assertEquals(List.of(RELAYED), sweep(interrupted));
            assertStartedAndLinked();
        }

        @Test
        void aRelayedOrderBeforeTheActionIsStoredIsNotLost() {
            report(IncidentType.WithOrder.BREAKDOWN);
            rivals.add(DynamoRacesTest.this::sweep);
            assertInstanceOf(
                    PerformIncidentAction.Outcome.Applied.class, perform(new IncidentAction.Start(), interrupted));
            assertStartedAndLinked();
        }

        @Test
        void aCrashAfterThePostLinksTheSameOrderWithTheSameKey() {
            report(IncidentType.WithOrder.BREAKDOWN);
            maintenance.beforeReplying(() -> {
                throw new IllegalStateException("process crashed");
            });
            assertThrows(UnexpectedRelayException.class, DynamoRacesTest.this::sweep);
            assertEquals(new Sending(1, clock.instant().plus(LEASE), Optional.empty()), stored().relay());
            assertEquals(List.of(), sweep());
            clock.advance(LEASE);
            sweep();
            assertEquals(new MaintenanceRelay.Linked(LINKED.orderId(), 2), stored().relay());
            assertEquals(1, maintenance.createdOrders());
            assertEquals(2, maintenance.requests().size());
            assertEquals(maintenance.requests().getFirst(), maintenance.requests().getLast());
        }

        private void assertStartedAndLinked() {
            InProgress started = assertInstanceOf(InProgress.class, stored());
            assertEquals(ADMIN.userId(), started.assigned().technicianId());
            assertEquals(LINKED, started.relay());
            assertEquals(4, started.version());
            assertEquals(1, maintenance.requests().size());
        }
    }

    /** Peticiones idénticas que llegan a la vez a varias instancias. */
    @Nested
    class SimultaneousReports {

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

    /** Cola real que no deja seguir a ninguna instancia hasta que todas han leído los mismos relés vencidos. */
    private record SynchronizedSweeps(RelayQueue queue, CyclicBarrier everyoneHasRead) implements RelayQueue {

        @Override
        public List<Incident> findDue(Instant now, int limit) {
            List<Incident> due = queue.findDue(now, limit);
            try {
                everyoneHasRead.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
                throw new AssertionError("Not every instance read the queue", failure);
            }
            return due;
        }

        @Override
        public SaveResult save(Incident incident, long expectedVersion) {
            return queue.save(incident, expectedVersion);
        }
    }
}
