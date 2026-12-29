package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.NotApplicable;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.Pending.Queued;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Datos del reporte original, que no cambian durante la vida de la incidencia. */
public record IncidentReport(
        IncidentId incidentId,
        ReportedVehicle vehicle,
        UserId userId,
        IncidentType type,
        IncidentDescription description,
        Optional<Location> location,
        Instant reportedAt,
        UUID correlationId) {

    void requireRelayOfActiveIncident(MaintenanceRelay relay) {
        requireRelayMatchingType(relay);
        if (type instanceof IncidentType.WithOrder && relay instanceof NotApplicable) {
            throw new IllegalArgumentException("An active incident that needs an order must have a relay");
        }
    }

    /** Al cerrar se cancela el relé nunca enviado, así que una incidencia cerrada no puede tenerlo en cola. */
    void requireRelayOfClosedIncident(MaintenanceRelay relay) {
        requireRelayMatchingType(relay);
        if (relay instanceof Queued) {
            throw new IllegalArgumentException("A closed incident must not have a relay that was never sent");
        }
    }

    private void requireRelayMatchingType(MaintenanceRelay relay) {
        if (type instanceof IncidentType.WithoutOrder && !(relay instanceof NotApplicable)) {
            throw new IllegalArgumentException("An incident without order must not have a relay");
        }
    }

    void requireStartAfterReport(Handling handling) {
        if (handling.lastChange(reportedAt).isBefore(reportedAt)) {
            throw new IllegalArgumentException("startedAt must not be before reportedAt");
        }
    }

    void requireClosingAfter(Handling handling, Instant closedAt) {
        requireStartAfterReport(handling);
        if (closedAt.isBefore(handling.lastChange(reportedAt))) {
            throw new IllegalArgumentException("closedAt must not be before the last change");
        }
    }

    /** Instante del siguiente cambio, que nunca retrocede aunque el reloj de otra instancia vaya adelantado. */
    Instant nextChange(Handling handling, Instant now) {
        Instant last = handling.lastChange(reportedAt);
        return now.isBefore(last) ? last : now;
    }
}
