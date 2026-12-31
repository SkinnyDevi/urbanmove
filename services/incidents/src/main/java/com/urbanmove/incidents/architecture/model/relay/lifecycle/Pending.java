package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.ClaimResult;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;

/** Relé que aún debe enviarse a `maintenance`. */
public sealed interface Pending extends MaintenanceRelay
        permits Queued, Sending, Waiting, Relaunched {

    /** Instante a partir del cual se puede reclamar. */
    Instant dueAt();

    /** Reserva el siguiente intento, que ya queda contado aunque el proceso caiga antes de enviarlo. */
    default ClaimResult claim(Instant now, RetryPolicy policy) {
        if (now.isBefore(dueAt())) {
            return new ClaimResult.NotDue();
        }
        if (policy.isExhaustedAfter(attempts())) {
            return new ClaimResult.Exhausted(new Failed(attempts(), recordedError().orElseGet(this::noReply)));
        }
        return new ClaimResult.Claimed(new Sending(attempts() + 1, policy.leaseFrom(now), recordedError()));
    }

    private RelayError noReply() {
        return new RelayError("Attempt " + attempts() + " ended without a recorded reply");
    }
}
