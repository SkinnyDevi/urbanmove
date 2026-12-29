package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.open;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.unit.Rivals;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** El relé frente a otras instancias, a un técnico y a la caída del proceso, sobre DynamoDB. */
class DynamoRelayRacesTest extends DynamoScenario {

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
        rivals.add(this::sweep);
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
        assertThrows(UnexpectedRelayException.class, this::sweep);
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
