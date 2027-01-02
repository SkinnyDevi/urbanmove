package com.urbanmove.identity.infrastructure.out.persistence.transaction;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Ejecuta `TransactWriteItems` reintentando los conflictos transitorios, y lee sus motivos de cancelación. */
public final class TransactionRetrier {

    public static final int DEFAULT_MAX_RETRIES = 3;

    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final String TRANSACTION_CONFLICT = "TransactionConflict";
    private static final long MIN_CONFLICT_BACKOFF_MS = 20L;
    private static final long MAX_CONFLICT_BACKOFF_MS = 100L;

    private final DynamoDbClient dynamo;
    private final int maxRetries;
    private final LongConsumer sleeper;
    private final Logger log;

    public TransactionRetrier(DynamoDbClient dynamo, int maxRetries, LongConsumer sleeper, Logger log) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxTxConflictRetries must be >= 0");
        }
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.maxRetries = maxRetries;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.log = Objects.requireNonNull(log, "log");
    }

    /** Un conflicto se reintenta aunque además falle una condición: el motivo definitivo es el del último intento. */
    public void execute(List<TransactWriteItem> items) {
        for (int attempt = 0; ; attempt++) {
            try {
                dynamo.transactWriteItems(r -> r.transactItems(items));
                return;
            } catch (TransactionCanceledException e) {
                if (!hasConflict(e.cancellationReasons()) || attempt >= maxRetries) {
                    throw e;
                }
                backOff(attempt + 1);
            }
        }
    }

    public static boolean conditionFailed(TransactionCanceledException canceled, int index) {
        List<CancellationReason> reasons = canceled.cancellationReasons();
        return reasons != null
                && index < reasons.size()
                && CONDITIONAL_CHECK_FAILED.equals(reasons.get(index).code());
    }

    public static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying DynamoDB transaction", e);
        }
    }

    private static boolean hasConflict(List<CancellationReason> reasons) {
        return reasons != null
                && reasons.stream().anyMatch(reason -> TRANSACTION_CONFLICT.equals(reason.code()));
    }

    private void backOff(int attempt) {
        long delayMs = ThreadLocalRandom.current().nextLong(MIN_CONFLICT_BACKOFF_MS, MAX_CONFLICT_BACKOFF_MS + 1);
        log.atWarn()
                .addKeyValue("attempt", attempt)
                .addKeyValue("retryInMs", delayMs)
                .log("DynamoDB transaction conflict, retrying");
        sleeper.accept(delayMs);
    }
}
