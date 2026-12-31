package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Relé nunca enviado: es el único que se cancela al cerrar la incidencia. */
public record Queued(Instant since) implements Pending {

    @Override
    public int attempts() {
        return 0;
    }

    @Override
    public Optional<RelayError> recordedError() {
        return Optional.empty();
    }

    @Override
    public Instant dueAt() {
        return since;
    }

    @Override
    public MaintenanceRelay afterClosing() {
        return new NotApplicable();
    }
}
