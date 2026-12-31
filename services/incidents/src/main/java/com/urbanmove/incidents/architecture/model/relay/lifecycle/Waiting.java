package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Espera hasta el siguiente intento tras un fallo transitorio. */
public record Waiting(int attempts, RelayError lastError, Instant retryAt) implements Pending {

    public Waiting {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be >= 1");
        }
    }

    @Override
    public Optional<RelayError> recordedError() {
        return Optional.of(lastError);
    }

    @Override
    public Instant dueAt() {
        return retryAt;
    }
}
