package com.urbanmove.incidents.architecture.ports.in.action;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.incident.ActionRejection;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentAction;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import java.util.UUID;

/** Puerto de entrada para actuar sobre una incidencia. */
public interface PerformIncidentAction {

    Outcome execute(Command command);

    /** Acción pedida y quién la pide. */
    record Command(Caller caller, IncidentId incidentId, IncidentAction action, UUID idempotencyKey) {
    }

    /** Resultado de la acción. */
    sealed interface Outcome {

        /** Acción aplicada. */
        record Applied(Incident incident) implements Outcome {
        }

        /** Petición repetida: la incidencia en su estado actual. */
        record Replayed(Incident incident) implements Outcome {
        }

        /** Quien llama no puede hacer esta acción. */
        record Forbidden() implements Outcome {
        }

        /** La incidencia no existe. */
        record NotFound(IncidentId incidentId) implements Outcome {
        }

        /** El estado de la incidencia o de su relé no admite la acción. */
        record InvalidTransition(Incident current, ActionRejection rejection) implements Outcome {
        }

        /** La clave se usó con otra operación, contenido o usuario. */
        record IdempotencyKeyReused() implements Outcome {
        }

        /** Otras escrituras simultáneas impidieron aplicarla. */
        record ConcurrentConflict() implements Outcome {
        }
    }
}
