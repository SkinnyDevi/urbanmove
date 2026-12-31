package com.urbanmove.rides.infrastructure.out.persistence.transaction;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Ejecuta `TransactWriteItems` reintentando solo los conflictos transitorios, y lee sus motivos de cancelación. */
public final class TransactionRetrier {

    public static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    public static final String TRANSACTION_CONFLICT = "TransactionConflict";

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
        this.dynamo = dynamo;
        this.maxRetries = maxRetries;
        this.sleeper = sleeper;
        this.log = log;
    }

    /**
     * `TransactionInProgress` se repite con el mismo `clientRequestToken` (la petición original puede confirmarse) y
     * `TransactionConflict` puro con un token nuevo (la anterior ya se canceló).
     */
    public void execute(List<TransactWriteItem> items) {
        TransactWriteItemsRequest request = newTransaction(items);
        for (int attempt = 1; ; attempt++) {
            try {
                dynamo.transactWriteItems(request);
                return;
            } catch (TransactionInProgressException e) {
                if (attempt > maxRetries) {
                    throw e;
                }
                backOff(attempt, "DynamoDB transaction in progress, retrying with same clientRequestToken");
            } catch (TransactionCanceledException e) {
                if (!isTransientConflict(e.cancellationReasons()) || attempt > maxRetries) {
                    throw e;
                }
                backOff(attempt, "DynamoDB transaction conflict, retrying with new clientRequestToken");
                request = newTransaction(items);
            }
        }
    }

    public static boolean hasReason(List<CancellationReason> reasons, String code) {
        return reasons != null && reasons.stream().anyMatch(reason -> code.equals(reason.code()));
    }

    public static boolean conditionFailed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && index >= 0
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

    private static boolean isTransientConflict(List<CancellationReason> reasons) {
        return hasReason(reasons, TRANSACTION_CONFLICT) && !hasReason(reasons, CONDITIONAL_CHECK_FAILED);
    }

    private static TransactWriteItemsRequest newTransaction(List<TransactWriteItem> items) {
        return TransactWriteItemsRequest.builder()
                .clientRequestToken(UUID.randomUUID().toString())
                .transactItems(items)
                .build();
    }

    private void backOff(int attempt, String message) {
        long delayMs = ThreadLocalRandom.current().nextLong(MIN_CONFLICT_BACKOFF_MS, MAX_CONFLICT_BACKOFF_MS + 1L);
        log.atWarn()
                .addKeyValue("attempt", attempt)
                .addKeyValue("retryInMs", delayMs)
                .log(message);
        sleeper.accept(delayMs);
    }
}
