package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Relé detenido por un fallo definitivo o por agotar los intentos. */
public record Failed(int attempts, RelayError error) implements MaintenanceRelay {

    public Failed {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be >= 1");
        }
    }

    @Override
    public Optional<RelayError> recordedError() {
        return Optional.of(error);
    }

    public Relaunched relaunch(Instant now) {
        return new Relaunched(now);
    }
}
