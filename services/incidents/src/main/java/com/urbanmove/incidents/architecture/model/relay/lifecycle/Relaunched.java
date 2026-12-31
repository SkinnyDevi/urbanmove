package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Relé relanzado por un administrador; la orden puede existir de un ciclo anterior. */
public record Relaunched(Instant since) implements Pending {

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
}
