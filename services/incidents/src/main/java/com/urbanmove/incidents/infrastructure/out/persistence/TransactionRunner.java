package com.urbanmove.incidents.infrastructure.out.persistence;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Ejecuta transacciones y repite, con espera aleatoria, las que chocan con otra simultánea. */
final class TransactionRunner {

    static final int MAX_ATTEMPTS = 4;
    static final Duration MIN_PAUSE = Duration.ofMillis(20);
    static final Duration MAX_PAUSE = Duration.ofMillis(100);

    private static final Logger log = LoggerFactory.getLogger(TransactionRunner.class);

    private final DynamoDbClient dynamo;
    private final RetryPause pause;

    TransactionRunner(DynamoDbClient dynamo, RetryPause pause) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.pause = Objects.requireNonNull(pause, "pause");
    }

    /** Un conflicto canceló el intento y exige otro token; una transacción en curso se repite con el mismo. */
    TransactionResult run(List<GuardedWrite> writes) {
        TransactWriteItemsRequest request = newRequest(writes);
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                dynamo.transactWriteItems(request);
                return new TransactionResult.Committed();
            } catch (TransactionInProgressException inProgress) {
                pauseAfter(attempt, "DynamoDB transaction still in progress");
            } catch (TransactionCanceledException canceled) {
                Cancellation cancellation = new Cancellation(writes, canceled);
                if (!cancellation.isPureConflict()) {
                    return guardFailedIn(cancellation);
                }
                pauseAfter(attempt, "DynamoDB transaction conflict");
                request = newRequest(writes);
            }
        }
        return new TransactionResult.Contended();
    }

    /** Relanza la cancelación si no se debe a ninguna condición. */
    private static TransactionResult guardFailedIn(Cancellation cancellation) {
        return cancellation.failedGuard()
                .map(guard -> new TransactionResult.GuardFailed(guard, cancellation.cause()))
                .orElseThrow(cancellation::cause);
    }

    private static TransactWriteItemsRequest newRequest(List<GuardedWrite> writes) {
        return TransactWriteItemsRequest.builder()
                .clientRequestToken(UUID.randomUUID().toString())
                .transactItems(writes.stream().map(GuardedWrite::request).toList())
                .build();
    }

    private void pauseAfter(int attempt, String collision) {
        log.atWarn().addKeyValue("attempt", attempt).addKeyValue("maxAttempts", MAX_ATTEMPTS).log(collision);
        if (attempt < MAX_ATTEMPTS) {
            pause.sleep(Duration.ofMillis(
                    ThreadLocalRandom.current().nextLong(MIN_PAUSE.toMillis(), MAX_PAUSE.toMillis() + 1)));
        }
    }
}
