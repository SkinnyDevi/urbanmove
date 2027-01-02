package com.urbanmove.incidents.architecture.model.incident.handling;

import java.time.Instant;

/** Atención recibida por una incidencia antes de cerrarse. */
public sealed interface Handling permits Unassigned, Assigned {

    /** Último cambio de la incidencia, contando desde que se reportó. */
    Instant lastChange(Instant reportedAt);
}
