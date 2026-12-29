package com.urbanmove.incidents.architecture.ports.in.relay;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.UUID;

/** Qué pasó con un relé procesado, con lo necesario para registrarlo en el log. */
public sealed interface RelayOutcome {

    IncidentId incidentId();

    UUID correlationId();

    /** Orden enlazada. */
    record Linked(IncidentId incidentId, UUID correlationId, int attempts, MaintenanceOrderId orderId)
            implements RelayOutcome {
    }

    /** Fallo transitorio: habrá otro intento en `retryAt`. */
    record WillRetry(IncidentId incidentId, UUID correlationId, int attempts, RelayError error, Instant retryAt)
            implements RelayOutcome {
    }

    /** Relé detenido hasta que lo relance un administrador. */
    record Failed(IncidentId incidentId, UUID correlationId, int attempts, RelayError error)
            implements RelayOutcome {
    }

    /** Otra instancia se adelantó o el relé ya no está vencido: no se ha llamado a `maintenance`. */
    record Skipped(IncidentId incidentId, UUID correlationId) implements RelayOutcome {
    }

    /** El intento dejó de ser el vigente antes de guardar su resultado, que se ignora. */
    record Superseded(IncidentId incidentId, UUID correlationId, int attempts, DeliveryResult result)
            implements RelayOutcome {
    }

    /** No se pudo guardar el resultado: el lease caducará y se repetirá el envío con la misma clave. */
    record NotRecorded(IncidentId incidentId, UUID correlationId, int attempts, DeliveryResult result)
            implements RelayOutcome {
    }
}
