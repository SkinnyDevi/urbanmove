package com.urbanmove.analytics.infrastructure.aws;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Espera en el arranque a que DynamoDB responda usando backoff exponencial con jitter. */
public final class StartupWait {

    public static final Duration MAX_WAIT = Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(StartupWait.class);
    private static final long FIRST_DELAY_MS = 500;
    private static final long MAX_DELAY_MS = 5_000;

    private StartupWait() {
    }

    public static void untilDynamoDbAnswers(DynamoDbClient dynamo) {
        Objects.requireNonNull(dynamo, "dynamo");
        untilAnswers(() -> dynamo.listTables(request -> request.limit(1)), MAX_WAIT, StartupWait::sleep);
    }

    static void untilAnswers(Runnable probe, Duration maxWait, LongConsumer sleeper) {
        long waited = 0;
        long delay = FIRST_DELAY_MS;
        while (true) {
            try {
                probe.run();
                return;
            } catch (SdkClientException exception) {
                if (waited >= maxWait.toMillis())
                    throw exception;
                long pause = delay / 2 + ThreadLocalRandom.current().nextLong(delay / 2 + 1);
                log.atWarn()
                        .addKeyValue("retryInMs", pause)
                        .addKeyValue("waitedMs", waited)
                        .addKeyValue("error", exception.getClass().getSimpleName())
                        .addKeyValue("reason", exception.getMessage())
                        .log("DynamoDB not reachable yet");
                sleeper.accept(pause);
                waited += pause;
                delay = Math.min(delay * 2, MAX_DELAY_MS);
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for DynamoDB", exception);
        }
    }
}
