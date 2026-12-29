package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Clave primaria de un elemento de la tabla. */
record ItemKey(String value) {

    private static final String INCIDENT = "INCIDENT#";
    private static final String RELAY = "RELAY#";
    private static final String IDEMPOTENCY = "IDEMPOTENCY#";

    static ItemKey ofIncident(IncidentId incidentId) {
        return new ItemKey(INCIDENT + incidentId.value());
    }

    static ItemKey ofRelay(IncidentId incidentId) {
        return new ItemKey(RELAY + incidentId.value());
    }

    static ItemKey ofIdempotency(UUID key) {
        return new ItemKey(IDEMPOTENCY + key);
    }

    boolean canExist() {
        return KeyLimit.PARTITION.admits(value);
    }

    /** Tamaño máximo que DynamoDB admite en cada parte de una clave: con más, la petición entera falla. */
    enum KeyLimit {

        PARTITION(2048),
        SORT(1024);

        private final int maxBytes;

        KeyLimit(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        boolean admits(String value) {
            return value.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
        }
    }
}
