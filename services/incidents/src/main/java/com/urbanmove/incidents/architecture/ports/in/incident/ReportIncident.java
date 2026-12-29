package com.urbanmove.incidents.architecture.ports.in.incident;

import com.urbanmove.incidents.architecture.model.access.Caller;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import java.util.Optional;
import java.util.UUID;

/** Puerto de entrada para reportar una incidencia. */
public interface ReportIncident {

    Outcome execute(Command command);

    /** Reporte del usuario. */
    record Command(
            Caller caller,
            VehicleId vehicleId,
            IncidentType type,
            IncidentDescription description,
            Optional<Location> location,
            UUID idempotencyKey,
            UUID correlationId) {
    }

    /** Resultado de reportar. */
    sealed interface Outcome {

        /** Incidencia creada. */
        record Reported(Incident incident) implements Outcome {
        }

        /** Petición repetida: la incidencia que creó la primera, en su estado actual. */
        record Replayed(Incident incident) implements Outcome {
        }

        /** Quien llama no puede reportar. */
        record Forbidden() implements Outcome {
        }

        /** La clave se usó con otra operación, contenido o usuario. */
        record IdempotencyKeyReused() implements Outcome {
        }

        /** El vehículo no existe. */
        record VehicleNotFound(VehicleId vehicleId) implements Outcome {
        }

        /** No se pudo comprobar el vehículo. */
        record AvailabilityUnavailable() implements Outcome {
        }

        /** Otras escrituras simultáneas impidieron guardarla. */
        record ConcurrentConflict() implements Outcome {
        }
    }
}
