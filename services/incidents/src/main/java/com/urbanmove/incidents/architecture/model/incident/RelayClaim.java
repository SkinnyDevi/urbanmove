package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;

/** Resultado de reclamar el relé de una incidencia. */
public sealed interface RelayClaim {

    /** Incidencia con el intento ya contado y la petición que hay que enviar. */
    record Claimed(Incident incident, Sending sending, MaintenanceOrderRequest request) implements RelayClaim {}

    /** Incidencia con el relé fallido porque el último intento caducó. */
    record Exhausted(Incident incident, Failed failed) implements RelayClaim {}

    /** No hay relé pendiente o aún no ha vencido. */
    record NotClaimable() implements RelayClaim {}
}
