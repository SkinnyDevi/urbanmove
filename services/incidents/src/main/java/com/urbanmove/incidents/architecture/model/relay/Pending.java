package com.urbanmove.incidents.architecture.model.relay;

import java.time.Instant;
import java.util.Optional;

/** Relé que aún debe enviarse a `maintenance`. */
public sealed interface Pending extends MaintenanceRelay
        permits Pending.Queued, Pending.Sending, Pending.Waiting, Pending.Relaunched {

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

    /** Relé nunca enviado: es el único que se cancela al cerrar la incidencia. */
    record Queued(Instant since) implements Pending {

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

    /** Intento en curso; si `leaseUntil` pasa sin resultado, el proceso cayó y se puede reclamar de nuevo. */
    record Sending(int attempt, Instant leaseUntil, Optional<RelayError> lastError) implements Pending {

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

    /** Espera hasta el siguiente intento tras un fallo transitorio. */
    record Waiting(int attempts, RelayError lastError, Instant retryAt) implements Pending {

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

    /** Relé relanzado por un administrador; la orden puede existir de un ciclo anterior. */
    record Relaunched(Instant since) implements Pending {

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

    /** Resultado de reclamar un relé pendiente. */
    sealed interface ClaimResult {

        /** Intento reservado para quien lo reclama. */
        record Claimed(Sending sending) implements ClaimResult {
        }

        /** El último intento caducó sin resultado, así que no se envía otra vez. */
        record Exhausted(Failed failed) implements ClaimResult {
        }

        /** Aún no ha vencido. */
        record NotDue() implements ClaimResult {
        }
    }
}
