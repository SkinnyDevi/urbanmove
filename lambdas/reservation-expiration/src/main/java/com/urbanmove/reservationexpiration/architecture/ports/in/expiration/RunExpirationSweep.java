package com.urbanmove.reservationexpiration.architecture.ports.in.expiration;

import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationRunSummary;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Puerto de entrada: ejecuta el barrido paginado de reservas vencidas hasta completar o alcanzar una guarda. */
public interface RunExpirationSweep {

    Result execute(Command command);

    /** Comando de ejecución del barrido con correlación, tamaño de lote y consulta del tiempo restante. */
    record Command(UUID batchCorrelationId, int maxBatchSize, LongSupplier remainingTimeMillis) {
        public Command {
            if (maxBatchSize < 1 || maxBatchSize > 200) {
                throw new IllegalArgumentException("maxBatchSize must be between 1 and 200");
            }
        }
    }

    /** Motivo por el que el barrido se detuvo antes de agotar las reservas pendientes. */
    enum StopReason {
        SAFETY_MARGIN_REACHED,
        ZERO_PROGRESS_WITH_HAS_MORE
    }

    /** Resultado cerrado de una ejecución del barrido. */
    sealed interface Result permits Result.Completed, Result.StoppedEarly, Result.Failed {

        /** Barrido completado con hasMore = false. */
        record Completed(ExpirationRunSummary summary) implements Result {
        }

        /** Barrido detenido de forma controlada; la siguiente invocación programada continuará. */
        record StoppedEarly(ExpirationRunSummary summary, StopReason reason) implements Result {
        }

        /** Barrido fallido al no poder completar un lote contra el servicio reservations. */
        record Failed(
                UUID batchCorrelationId,
                int totalExpired,
                int batchesProcessed,
                int totalAttempts,
                String reason,
                Throwable cause) implements Result {

            public Failed {
                if (totalExpired < 0) {
                    throw new IllegalArgumentException("totalExpired must be >= 0");
                }
                if (batchesProcessed < 0) {
                    throw new IllegalArgumentException("batchesProcessed must be >= 0");
                }
                if (totalAttempts < 0) {
                    throw new IllegalArgumentException("totalAttempts must be >= 0");
                }
            }
        }
    }
}
