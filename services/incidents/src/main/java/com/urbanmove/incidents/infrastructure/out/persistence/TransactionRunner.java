package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.infrastructure.out.persistence.TableWrites.GuardedWrite;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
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

    /** Resultado sellado de una transacción. */
    sealed interface TransactionResult {

        /** Todo guardado. */
        record Committed() implements TransactionResult {
        }

        /** No se cumplió una condición y no se ha guardado nada. */
        record GuardFailed(GuardedWrite.Guard guard, TransactionCanceledException cause) implements TransactionResult {
        }

        /** Otras transacciones simultáneas la impidieron en todos los intentos. */
        record Contended() implements TransactionResult {
        }
    }

    /** Cancelación de una transacción, con el motivo de cada escritura en el mismo orden. */
    private record Cancellation(List<GuardedWrite> writes, TransactionCanceledException cause) {

        private static final String NO_REASON = "None";
        private static final String CONDITION_FAILED = "ConditionalCheckFailed";
        private static final String CONFLICT = "TransactionConflict";

        Optional<GuardedWrite.Guard> failedGuard() {
            List<String> codes = codes();
            return IntStream.range(0, Math.min(writes.size(), codes.size()))
                    .filter(position -> codes.get(position).equals(CONDITION_FAILED))
                    .mapToObj(position -> writes.get(position).guard())
                    .min(GuardedWrite.Guard::compareTo);
        }

        /** Ningún otro motivo la impidió, así que se puede repetir. */
        boolean isPureConflict() {
            List<String> codes = codes();
            return codes.contains(CONFLICT)
                    && codes.stream().allMatch(code -> code.equals(CONFLICT) || code.equals(NO_REASON));
        }

        private List<String> codes() {
            return cause.cancellationReasons().stream()
                    .map(reason -> Objects.requireNonNullElse(reason.code(), NO_REASON))
                    .toList();
        }
    }

    /** Espera entre dos intentos de una transacción. */
    @FunctionalInterface
    interface RetryPause {

        void sleep(Duration duration);

        static void sleepThread(Duration duration) {
            try {
                Thread.sleep(duration);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting to retry a transaction", interrupted);
            }
        }
    }
}
