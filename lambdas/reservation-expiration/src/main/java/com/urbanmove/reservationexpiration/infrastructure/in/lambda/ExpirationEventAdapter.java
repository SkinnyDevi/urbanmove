package com.urbanmove.reservationexpiration.infrastructure.in.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationRunSummary;
import com.urbanmove.reservationexpiration.architecture.ports.in.expiration.RunExpirationSweep;
import com.urbanmove.reservationexpiration.infrastructure.logging.JsonLogEncoder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** Adaptador primario puro de eventos ScheduledEvent de EventBridge (sin dependencias de config). */
public final class ExpirationEventAdapter {

    private static final Logger log = LoggerFactory.getLogger(ExpirationEventAdapter.class);
    private static final String ZERO_PROGRESS_ALERT = "EXPIRATION_ZERO_PROGRESS";

    private final RunExpirationSweep useCase;
    private final BatchSize maxBatchSize;
    private final Supplier<UUID> correlationIdSupplier;

    public ExpirationEventAdapter(RunExpirationSweep useCase, BatchSize maxBatchSize) {
        this(useCase, maxBatchSize, UUID::randomUUID);
    }

    public ExpirationEventAdapter(
            RunExpirationSweep useCase,
            BatchSize maxBatchSize,
            Supplier<UUID> correlationIdSupplier) {
        this.useCase = Objects.requireNonNull(useCase, "useCase");
        this.maxBatchSize = Objects.requireNonNull(maxBatchSize, "maxBatchSize");
        this.correlationIdSupplier = Objects.requireNonNull(correlationIdSupplier, "correlationIdSupplier");
    }

    public Map<String, Object> handle(ScheduledEvent event, Context context) {
        UUID batchCorrelationId = correlationIdSupplier.get();
        String previousCorrelationId = MDC.get(JsonLogEncoder.CORRELATION_ID);
        MDC.put(JsonLogEncoder.CORRELATION_ID, batchCorrelationId.toString());
        try {
            LongSupplier remainingTimeMillis = () -> context != null
                    ? context.getRemainingTimeInMillis()
                    : Long.MAX_VALUE;
            RunExpirationSweep.Result result = useCase.execute(
                    new RunExpirationSweep.Command(batchCorrelationId, maxBatchSize, remainingTimeMillis));

            return switch (result) {
                case RunExpirationSweep.Result.Completed completed -> onCompleted(completed.summary());
                case RunExpirationSweep.Result.StoppedEarly stopped -> onStoppedEarly(stopped.summary(), stopped.reason());
                case RunExpirationSweep.Result.Failed failed -> throw onFailed(failed);
            };
        } finally {
            if (previousCorrelationId == null) {
                MDC.remove(JsonLogEncoder.CORRELATION_ID);
            } else {
                MDC.put(JsonLogEncoder.CORRELATION_ID, previousCorrelationId);
            }
        }
    }

    private static Map<String, Object> onCompleted(ExpirationRunSummary summary) {
        log.atInfo()
                .addKeyValue("batchCorrelationId", summary.batchCorrelationId().toString())
                .addKeyValue("expiredCount", summary.totalExpired())
                .addKeyValue("batchesProcessed", summary.batchesProcessed())
                .addKeyValue("hasMore", summary.hasMore())
                .addKeyValue("attempts", summary.totalAttempts())
                .log("Reservation expiration sweep completed");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "COMPLETED");
        payload.put("batchCorrelationId", summary.batchCorrelationId().toString());
        payload.put("expiredCount", summary.totalExpired());
        payload.put("batchesProcessed", summary.batchesProcessed());
        payload.put("hasMore", summary.hasMore());
        payload.put("attempts", summary.totalAttempts());
        return Collections.unmodifiableMap(payload);
    }

    private static Map<String, Object> onStoppedEarly(
            ExpirationRunSummary summary,
            RunExpirationSweep.StopReason reason) {
        if (reason == RunExpirationSweep.StopReason.ZERO_PROGRESS_WITH_HAS_MORE) {
            log.atError()
                    .addKeyValue("alert", ZERO_PROGRESS_ALERT)
                    .addKeyValue("batchCorrelationId", summary.batchCorrelationId().toString())
                    .addKeyValue("expiredCount", summary.totalExpired())
                    .addKeyValue("batchesProcessed", summary.batchesProcessed())
                    .addKeyValue("hasMore", summary.hasMore())
                    .addKeyValue("attempts", summary.totalAttempts())
                    .addKeyValue("stopReason", reason.name())
                    .log("Reservation expiration sweep made zero progress with remaining items");
        } else {
            log.atWarn()
                    .addKeyValue("batchCorrelationId", summary.batchCorrelationId().toString())
                    .addKeyValue("expiredCount", summary.totalExpired())
                    .addKeyValue("batchesProcessed", summary.batchesProcessed())
                    .addKeyValue("hasMore", summary.hasMore())
                    .addKeyValue("attempts", summary.totalAttempts())
                    .addKeyValue("stopReason", reason.name())
                    .log("Reservation expiration sweep stopped early; next scheduled invocation will continue");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "STOPPED_EARLY");
        payload.put("stopReason", reason.name());
        payload.put("batchCorrelationId", summary.batchCorrelationId().toString());
        payload.put("expiredCount", summary.totalExpired());
        payload.put("batchesProcessed", summary.batchesProcessed());
        payload.put("hasMore", summary.hasMore());
        payload.put("attempts", summary.totalAttempts());
        return Collections.unmodifiableMap(payload);
    }

    private static ExpirationSweepFailedException onFailed(RunExpirationSweep.Result.Failed failed) {
        log.atError()
                .addKeyValue("batchCorrelationId", failed.batchCorrelationId().toString())
                .addKeyValue("expiredCount", failed.totalExpired())
                .addKeyValue("batchesProcessed", failed.batchesProcessed())
                .addKeyValue("attempts", failed.totalAttempts())
                .addKeyValue("reason", failed.reason())
                .setCause(failed.cause())
                .log("Reservation expiration sweep failed");

        return new ExpirationSweepFailedException(
                failed.batchCorrelationId(),
                failed.totalExpired(),
                failed.batchesProcessed(),
                failed.totalAttempts(),
                failed.reason(),
                failed.cause());
    }
}
