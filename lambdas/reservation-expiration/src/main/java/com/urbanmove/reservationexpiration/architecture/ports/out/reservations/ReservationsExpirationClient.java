package com.urbanmove.reservationexpiration.architecture.ports.out.reservations;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationBatch;
import java.util.UUID;

/** Puerto de salida: solicita al servicio reservations la expiración de un lote de reservas vencidas. */
public interface ReservationsExpirationClient {

    CallOutcome expireBatch(UUID batchCorrelationId, BatchSize maxBatchSize);

    /** Resultado cerrado de la llamada de expiración de un lote. */
    sealed interface CallOutcome permits CallOutcome.Succeeded, CallOutcome.Failed {

        /** El servicio devolvió un lote válido tras el número de intentos indicado. */
        record Succeeded(ExpirationBatch batch, int attempts) implements CallOutcome {
            public Succeeded {
                if (attempts < 1) {
                    throw new IllegalArgumentException("attempts must be >= 1");
                }
            }
        }

        /** La llamada falló de forma no recuperable o tras agotar los reintentos configurados. */
        record Failed(int attempts, String reason, Throwable cause) implements CallOutcome {
            public Failed {
                if (attempts < 0) {
                    throw new IllegalArgumentException("attempts must be >= 0");
                }
            }
        }
    }
}
