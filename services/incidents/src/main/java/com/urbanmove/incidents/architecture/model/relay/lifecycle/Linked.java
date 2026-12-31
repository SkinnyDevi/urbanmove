package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.util.Optional;

/** Orden de `maintenance` enlazada (terminal). */
public record Linked(MaintenanceOrderId orderId, int attempts) implements MaintenanceRelay {

    public Linked {
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must be >= 0");
        }
    }

    @Override
    public Optional<RelayError> recordedError() {
        return Optional.empty();
    }

    @Override
    public MaintenanceRelay linkTo(MaintenanceOrderId otherOrderId) {
        return this;
    }
}
