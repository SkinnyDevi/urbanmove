package com.urbanmove.incidents.infrastructure.out.maintenance;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.IncidentSamples.POLICY;
import static com.urbanmove.incidents.IncidentSamples.T0;
import static com.urbanmove.incidents.IncidentSamples.VEHICLE;

import com.urbanmove.incidents.IncidentSamples;
import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident.RelayClaim;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.MaintenanceOrderRequest;
import com.urbanmove.incidents.architecture.ports.out.maintenance.ActiveOrderReply;
import com.urbanmove.incidents.architecture.ports.out.maintenance.OpenOrderReply;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.security.JwtSecret;
import com.urbanmove.incidents.infrastructure.security.ServiceTokenIssuer;
import java.time.Clock;
import java.time.Duration;

/** Llamadas del adaptador real a un `maintenance` de prueba. */
record MaintenanceAdapter(HttpMaintenanceOrders orders) {

    static MaintenanceAdapter callingTo(ServiceUrl url) {
        return callingTo(url, TimedHttpClient.MAX_TIMEOUT, Clock.systemUTC());
    }

    static MaintenanceAdapter callingTo(ServiceUrl url, Duration timeout, Clock clock) {
        JwtSecret secret = new JwtSecret("test-only-secret-of-32-characters");
        return new MaintenanceAdapter(new HttpMaintenanceOrders(
                new TimedHttpClient(timeout), url, new ServiceTokenIssuer(secret, clock)));
    }

    OpenOrderReply open() {
        return orders.open(requestFor(IncidentType.WithOrder.BREAKDOWN, "Broken."), CORRELATION_ID);
    }

    ActiveOrderReply findActive() {
        return orders.findActive(VEHICLE.vehicleId(), CORRELATION_ID);
    }

    /** La misma petición que forma el dominio al reclamar el relé. */
    static MaintenanceOrderRequest requestFor(IncidentType type, String description) {
        Open incident = Open.from(IncidentSamples.report(INCIDENT_ID, type, description));
        if (incident.claimRelay(T0, POLICY) instanceof RelayClaim.Claimed claimed) {
            return claimed.request();
        }
        throw new AssertionError("The relay is not claimable");
    }
}
