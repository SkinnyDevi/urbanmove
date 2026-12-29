package com.urbanmove.incidents.architecture.ports.out.maintenance;

/** Fallo común a cualquier llamada a `maintenance`. */
public sealed interface MaintenanceFailure extends OpenOrderReply, ActiveOrderReply {

    /** Pide reducir el ritmo de llamadas. */
    record Overloaded() implements MaintenanceFailure {
    }

    /** Falló al procesar la llamada. */
    record ServerFailure() implements MaintenanceFailure {
    }

    /** No se pudo conectar o no respondió a tiempo. */
    record Unreachable() implements MaintenanceFailure {
    }

    /** Respondió algo que no cumple su contrato. */
    record UnreadableReply() implements MaintenanceFailure {
    }

    /** Rechazó la llamada, y repetirla daría lo mismo; `detail` orienta al administrador. */
    record Refused(String detail) implements MaintenanceFailure {
    }
}
