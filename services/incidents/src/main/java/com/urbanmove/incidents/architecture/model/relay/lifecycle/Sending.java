package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Intento en curso; si `leaseUntil` pasa sin resultado, el proceso cayó y se puede reclamar de nuevo. */
public record Sending(int attempt, Instant leaseUntil, Optional<RelayError> lastError) implements Pending {

    public Sending {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
    }

    @Override
    public int attempts() {
        return attempt;
    }

    @Override
    public Optional<RelayError> recordedError() {
        return lastError;
    }

    @Override
    public Instant dueAt() {
        return leaseUntil;
    }

    MaintenanceRelay retryLater(RelayError error, Instant now, RetryPolicy policy) {
        if (policy.isExhaustedAfter(attempt)) {
            return new Failed(attempt, error);
        }
        return new Waiting(attempt, error, policy.retryAt(attempt, now));
    }
}
