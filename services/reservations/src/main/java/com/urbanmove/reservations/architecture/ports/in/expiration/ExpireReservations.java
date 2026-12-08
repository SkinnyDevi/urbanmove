package com.urbanmove.reservations.architecture.ports.in.expiration;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import java.time.Instant;
import java.util.List;

/** Puerto de entrada: barrido por lotes de reservas activas vencidas (`ACTIVE -> EXPIRED`). */
public interface ExpireReservations {

    Result execute(Command command);

    /** Orden de barrido acotado de reservas vencidas. */
    record Command(Caller caller, int maxBatchSize) {
    }

    /** Resumen del lote procesado junto con las reservas expiradas. */
    record BatchSummary(
            int expiredCount,
            List<ReservationId> reservationIds,
            boolean hasMore,
            Instant processedAt) {

        public BatchSummary {
            reservationIds = List.copyOf(reservationIds);
        }
    }

    /** Resultado sellado del barrido de expiración. */
    sealed interface Result permits Result.Completed, Result.Forbidden {

        record Completed(BatchSummary summary) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
