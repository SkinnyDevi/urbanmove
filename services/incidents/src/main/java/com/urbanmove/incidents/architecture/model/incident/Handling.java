package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.access.UserId;
import java.time.Instant;

/** Atención recibida por una incidencia antes de cerrarse. */
public sealed interface Handling permits Handling.Unassigned, Handling.Assigned {

    /** Último cambio de la incidencia, contando desde que se reportó. */
    Instant lastChange(Instant reportedAt);

    /** Técnico que la atiende y cuándo empezó. */
    record Assigned(UserId technicianId, Instant startedAt) implements Handling {

        @Override
        public Instant lastChange(Instant reportedAt) {
            return startedAt;
        }
    }

    /** Ningún técnico ha empezado a atenderla. */
    record Unassigned() implements Handling {

        @Override
        public Instant lastChange(Instant reportedAt) {
            return reportedAt;
        }
    }
}
