package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;

import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import com.urbanmove.incidents.architecture.usecases.relay.RelayPendingIncidentsUseCase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Escenario común del relé: almacén, `maintenance` y dos instancias del servicio con el mismo reloj. */
abstract class RelayTestSupport {

    static final Duration LEASE = Duration.ofSeconds(30);

    final InMemoryIncidentStore store = new InMemoryIncidentStore();
    final FakeMaintenance maintenance = new FakeMaintenance();
    final MutableClock clock = new MutableClock(T0);
    private final RelayPendingIncidentsUseCase relay = newInstance();
    private final RelayPendingIncidentsUseCase otherInstance = newInstance();
    final PerformIncidentActionUseCase actions = new PerformIncidentActionUseCase(store, store, store, clock);

    private RelayPendingIncidentsUseCase newInstance() {
        return new RelayPendingIncidentsUseCase(store, store, maintenance, POLICY, clock);
    }

    List<RelayOutcome> sweep() {
        return sweep(10);
    }

    List<RelayOutcome> sweep(int limit) {
        List<RelayOutcome> outcomes = new ArrayList<>();
        sweepInto(outcomes, limit);
        return outcomes;
    }

    /** Barrido cuyos resultados se conservan aunque termine con una excepción. */
    void sweepInto(List<RelayOutcome> received, int limit) {
        relay.execute(limit, received::add);
    }

    void sweepWith(Consumer<RelayOutcome> receiver) {
        relay.execute(10, receiver);
    }

    void sweepFromAnotherInstance() {
        otherInstance.execute(10, outcome -> { });
    }

    MaintenanceRelay storedRelay() {
        return store.only().relay();
    }

    Incident perform(IncidentAction action) {
        actions.execute(new PerformIncidentAction.Command(ADMIN, INCIDENT_ID, action, UUID.randomUUID()));
        return store.only();
    }
}
