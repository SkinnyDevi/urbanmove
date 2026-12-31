package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.util.Optional;

/** No hay orden que abrir: el tipo no la necesita o la incidencia se cerró antes del primer envío. */
public record NotApplicable() implements MaintenanceRelay {

    @Override
    public int attempts() {
        return 0;
    }

    @Override
    public Optional<RelayError> recordedError() {
        return Optional.empty();
    }

    @Override
    public MaintenanceRelay linkTo(MaintenanceOrderId orderId) {
        return this;
    }
}
