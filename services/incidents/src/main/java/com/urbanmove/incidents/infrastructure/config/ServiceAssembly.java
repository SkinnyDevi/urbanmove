package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.RetryPolicy;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentReader;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.architecture.usecases.action.PerformIncidentActionUseCase;
import com.urbanmove.incidents.architecture.usecases.incident.GetIncidentUseCase;
import com.urbanmove.incidents.architecture.usecases.incident.ListIncidentsUseCase;
import com.urbanmove.incidents.architecture.usecases.incident.ReportIncidentUseCase;
import com.urbanmove.incidents.architecture.usecases.relay.RelayPendingIncidentsUseCase;
import com.urbanmove.incidents.infrastructure.config.IncidentsApplication.Connections;
import com.urbanmove.incidents.infrastructure.health.DynamoDbHealthCheck;
import com.urbanmove.incidents.infrastructure.health.HealthCheckHandler;
import com.urbanmove.incidents.infrastructure.health.HttpServiceHealthCheck;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest;
import com.urbanmove.incidents.infrastructure.in.http.IncidentsHttpApi;
import com.urbanmove.incidents.infrastructure.in.http.IncidentsHttpApi.UseCases;
import com.urbanmove.incidents.infrastructure.in.http.TokenVerifier;
import com.urbanmove.incidents.infrastructure.out.availability.HttpVehicleCatalog;
import com.urbanmove.incidents.infrastructure.out.availability.LookupRetries;
import com.urbanmove.incidents.infrastructure.out.maintenance.HttpMaintenanceOrders;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentReader;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentWriter;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoRelayQueue;
import com.urbanmove.incidents.infrastructure.security.ServiceTokenIssuer;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Une los casos de uso con sus adaptadores. */
record ServiceAssembly(ServiceConfig config, Connections connections, CurrentRequest currentRequest, Clock clock) {

    private static final String SERVICE_NAME = "incidents-service";

    IncidentsHttpApi api() {
        return new IncidentsHttpApi(
                useCases(), new TokenVerifier(config.jwtSecret(), clock), currentRequest, health());
    }

    RelayPendingIncidents relay() {
        return new RelayPendingIncidentsUseCase(
                new DynamoRelayQueue(connections.dynamo(), config.table()),
                reader(),
                new HttpMaintenanceOrders(
                        connections.http(), config.maintenance(), new ServiceTokenIssuer(config.jwtSecret(), clock)),
                RetryPolicy.standard(longest -> ThreadLocalRandom.current().nextLong(longest + 1)),
                clock);
    }

    private UseCases useCases() {
        IdempotencyStore keys = new DynamoIdempotencyStore(connections.dynamo(), config.table());
        IncidentWriter writer = new DynamoIncidentWriter(connections.dynamo(), config.table(), clock);
        return new UseCases(
                reportIncident(keys, writer),
                new GetIncidentUseCase(reader()),
                new ListIncidentsUseCase(reader()),
                new PerformIncidentActionUseCase(keys, reader(), writer, clock));
    }

    private ReportIncident reportIncident(IdempotencyStore keys, IncidentWriter writer) {
        VehicleCatalog vehicles = new HttpVehicleCatalog(
                connections.http(), config.availability(), LookupRetries.standard(), currentRequest);
        return new ReportIncidentUseCase(
                keys, reader(), writer, vehicles, clock, () -> new IncidentId("inc-" + UUID.randomUUID()));
    }

    private IncidentReader reader() {
        return new DynamoIncidentReader(connections.dynamo(), config.table());
    }

    private HealthCheckHandler health() {
        return new HealthCheckHandler(SERVICE_NAME, List.of(
                new DynamoDbHealthCheck(connections.dynamo(), config.table()),
                new HttpServiceHealthCheck("availability", connections.http(), config.availability()),
                new HttpServiceHealthCheck("maintenance", connections.http(), config.maintenance())));
    }
}
