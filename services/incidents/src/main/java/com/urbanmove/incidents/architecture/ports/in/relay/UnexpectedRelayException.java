package com.urbanmove.incidents.architecture.ports.in.relay;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import java.util.UUID;

/** Error inesperado al procesar un relé, con la incidencia a la que pertenece. */
public class UnexpectedRelayException extends RuntimeException {

    private final IncidentId incidentId;
    private final UUID correlationId;

    public UnexpectedRelayException(IncidentId incidentId, UUID correlationId, Throwable cause) {
        super("Unexpected failure while relaying incident " + incidentId.value(), cause);
        this.incidentId = incidentId;
        this.correlationId = correlationId;
    }

    public IncidentId incidentId() {
        return incidentId;
    }

    public UUID correlationId() {
        return correlationId;
    }
}
