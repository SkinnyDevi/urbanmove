package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ERROR;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.REASON;
import static com.urbanmove.incidents.unit.IncidentSamples.RESOLUTION;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.InProgress;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling.Assigned;
import com.urbanmove.incidents.architecture.model.incident.Handling.Unassigned;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident.Resolved;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Failed;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.Linked;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import com.urbanmove.incidents.architecture.model.relay.Pending.Waiting;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Incidencias en cada combinación posible de estado y relé, con instantes de nanosegundos. */
interface StoredIncidents {

    Instant REPORTED_AT = T0.plusNanos(1);
    Instant STARTED_AT = T0.plusNanos(1_002);
    Instant CLOSED_AT = T0.plusNanos(1_000_003);
    Instant DUE_AT = T0.plusNanos(123_456_789);

    List<Location> LOCATIONS = List.of(
            new Location(28.0725, -15.4514), new Location(-0.0, Double.MIN_VALUE), new Location(1e-7, -180));

    /** Los que admite una incidencia que necesita orden y sigue activa. */
    List<MaintenanceRelay> ACTIVE_RELAYS = List.of(
            new Queued(DUE_AT),
            new Sending(1, DUE_AT, Optional.empty()),
            new Sending(2, DUE_AT, Optional.of(ERROR)),
            new Waiting(3, ERROR, DUE_AT),
            new Relaunched(DUE_AT),
            new Linked(ORDER_ID, 4),
            new Failed(5, ERROR));

    static Stream<Incident> all() {
        Stream<Incident> withoutOrder = everyState(IncidentType.WithoutOrder.MISSING_VEHICLE, new NotApplicable());
        Stream<Incident> cancelled = closed(report(IncidentType.WithOrder.BREAKDOWN), new NotApplicable());
        Stream<Incident> withOrder = ACTIVE_RELAYS.stream()
                .flatMap(relay -> everyState(IncidentType.WithOrder.BREAKDOWN, relay));
        return Stream.of(withoutOrder, cancelled, withOrder).flatMap(incidents -> incidents);
    }

    static IncidentReport report(IncidentType type) {
        return report(type, Optional.of(LOCATIONS.getFirst()));
    }

    static IncidentReport report(IncidentType type, Optional<Location> location) {
        return new IncidentReport(
                INCIDENT_ID, VEHICLE, USER.userId(), type, new IncidentDescription("Freno roto \uD83D\uDEB2"),
                location, REPORTED_AT, CORRELATION_ID);
    }

    private static Stream<Incident> everyState(IncidentType type, MaintenanceRelay relay) {
        IncidentReport report = report(type);
        Stream<Incident> active = Stream.of(
                new Open(report, relay, 1), new InProgress(report, assigned(), relay, Long.MAX_VALUE));
        return relay instanceof Queued ? active : Stream.concat(active, closed(report, relay));
    }

    private static Stream<Incident> closed(IncidentReport report, MaintenanceRelay relay) {
        return Stream.of(
                new Resolved(report, assigned(), RESOLUTION, CLOSED_AT, relay, 3),
                new Rejected(report, assigned(), REASON, CLOSED_AT, relay, 3),
                new Rejected(report, new Unassigned(), REASON, CLOSED_AT, relay, 2));
    }

    private static Assigned assigned() {
        return new Assigned(TECHNICIAN.userId(), STARTED_AT);
    }
}
