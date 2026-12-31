package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.POLICY;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;

import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.action.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.ports.in.action.PerformIncidentAction;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceOrders;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import com.urbanmove.incidents.architecture.usecases.incident.ReportIncidentUseCase;
import com.urbanmove.incidents.architecture.usecases.relay.RelayPendingIncidentsUseCase;
import com.urbanmove.incidents.integration.LocalStack.TestTable;
import com.urbanmove.incidents.unit.FakeMaintenance;
import com.urbanmove.incidents.unit.MutableClock;
import com.urbanmove.incidents.unit.PersistencePorts;
import com.urbanmove.incidents.unit.Rivals;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Casos de uso reales sobre una tabla propia de DynamoDB, con `maintenance` y el reloj simulados. */
abstract class DynamoScenario {

    static final Duration LEASE = Duration.ofSeconds(30);

    final TestTable table = TestTable.create();
    final MutableClock clock = new MutableClock(T0.plusNanos(123_456_789));
    final FakeMaintenance maintenance = new FakeMaintenance();
    final PersistencePorts ports = table.ports(clock);

    ReportIncident.Outcome report(IncidentType type) {
        VehicleCatalog vehicles = vehicleId -> new VehicleCatalog.VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());
        return new ReportIncidentUseCase(
                        ports.keys(), ports.reader(), ports.writer(), vehicles, clock, () -> INCIDENT_ID)
                .execute(reportCommand(type, UUID.randomUUID()));
    }

    static ReportIncident.Command reportCommand(IncidentType type, UUID key) {
        return new ReportIncident.Command(
                USER, VEHICLE.vehicleId(), type, new IncidentDescription("Broken."), Optional.empty(), key,
                CORRELATION_ID);
    }

    PerformIncidentAction.Outcome perform(IncidentAction action) {
        return perform(action, ports.writer());
    }

    PerformIncidentAction.Outcome perform(IncidentAction action, IncidentWriter writer) {
        return new PerformIncidentActionUseCase(ports.keys(), ports.reader(), writer, clock)
                .execute(new PerformIncidentAction.Command(ADMIN, INCIDENT_ID, action, UUID.randomUUID()));
    }

    List<RelayOutcome> sweep() {
        return sweep(ports.queue());
    }

    MaintenanceOrders orders() {
        return maintenance;
    }

    /** Barrido de otra instancia del servicio, que ve la cola a través de `queue`. */
    List<RelayOutcome> sweep(RelayQueue queue) {
        List<RelayOutcome> outcomes = new ArrayList<>();
        relayingFrom(queue).execute(10, outcomes::add);
        return outcomes;
    }

    RelayPendingIncidents relayingFrom(RelayQueue queue) {
        return new RelayPendingIncidentsUseCase(queue, ports.reader(), orders(), POLICY, clock);
    }

    Incident stored() {
        return ports.stored(INCIDENT_ID);
    }

    /** Escrituras reales precedidas, una a una, por lo que otro proceso escribe justo antes. */
    record InterruptedWrites(PersistencePorts real, Rivals rivals) implements IncidentWriter, RelayQueue {

        @Override
        public CreateResult create(Open incident, IdempotencyRecord idempotency) {
            rivals.runNext();
            return real.writer().create(incident, idempotency);
        }

        @Override
        public UpdateResult update(Incident incident, long expectedVersion, IdempotencyRecord idempotency) {
            rivals.runNext();
            return real.writer().update(incident, expectedVersion, idempotency);
        }

        @Override
        public List<Incident> findDue(Instant now, int limit) {
            return real.queue().findDue(now, limit);
        }

        @Override
        public SaveResult save(Incident incident, long expectedVersion) {
            rivals.runNext();
            return real.queue().save(incident, expectedVersion);
        }
    }
}
