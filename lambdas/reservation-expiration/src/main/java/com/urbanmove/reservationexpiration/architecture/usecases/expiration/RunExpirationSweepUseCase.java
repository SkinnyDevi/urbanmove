package com.urbanmove.reservationexpiration.architecture.usecases.expiration;

import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationBatch;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationRunSummary;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient.CallOutcome;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Caso de uso: recorre los lotes de reservas vencidas respetando el margen de seguridad y la guarda de progreso. */
public final class RunExpirationSweepUseCase implements RunExpirationSweep {

    private final ReservationsExpirationClient client;
    private final Duration safetyMargin;

    public RunExpirationSweepUseCase(ReservationsExpirationClient client, Duration safetyMargin) {
        this.client = Objects.requireNonNull(client, "client");
        this.safetyMargin = Objects.requireNonNull(safetyMargin, "safetyMargin");
        if (this.safetyMargin.isNegative()) {
            throw new IllegalArgumentException("safetyMargin must be >= 0");
        }
    }

    @Override
    public Result execute(Command command) {
        UUID batchCorrelationId = command.batchCorrelationId();
        BatchSize maxBatchSize = command.maxBatchSize();
        LongSupplier remainingTimeMillis = command.remainingTimeMillis();

        int totalExpired = 0;
        int batchesProcessed = 0;
        int totalAttempts = 0;
        long safetyMarginMillis = safetyMargin.toMillis();

        while (true) {
            if (remainingTimeMillis.getAsLong() <= safetyMarginMillis) {
                return new Result.StoppedEarly(
                        new ExpirationRunSummary(
                                batchCorrelationId, totalExpired, batchesProcessed, true, totalAttempts),
                        StopReason.SAFETY_MARGIN_REACHED);
            }

            CallOutcome outcome = client.expireBatch(batchCorrelationId, maxBatchSize);
            switch (outcome) {
                case CallOutcome.Failed failed -> {
                    totalAttempts += failed.attempts();
                    return new Result.Failed(
                            batchCorrelationId,
                            totalExpired,
                            batchesProcessed,
                            totalAttempts,
                            failed.reason(),
                            failed.cause());
                }
                case CallOutcome.Succeeded succeeded -> {
                    ExpirationBatch batch = succeeded.batch();
                    totalExpired += batch.expiredCount();
                    batchesProcessed++;
                    totalAttempts += succeeded.attempts();

                    if (!batch.hasMore()) {
                        return new Result.Completed(new ExpirationRunSummary(
                                batchCorrelationId, totalExpired, batchesProcessed, false, totalAttempts));
                    }
                    if (batch.expiredCount() == 0) {
                        return new Result.StoppedEarly(
                                new ExpirationRunSummary(
                                        batchCorrelationId, totalExpired, batchesProcessed, true, totalAttempts),
                                StopReason.ZERO_PROGRESS_WITH_HAS_MORE);
                    }
                }
            }
        }
    }
}
