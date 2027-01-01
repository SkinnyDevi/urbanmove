package com.urbanmove.zones.infrastructure.aws;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Al arrancar, espera a que DynamoDB responda (backoff exponencial con jitter) en vez de cerrar el servicio. */
public final class StartupWait {
    public static final Duration MAX_WAIT = Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(StartupWait.class);
    private static final long FIRST_DELAY_MS = 500;
    private static final long MAX_DELAY_MS = 5_000;

    private StartupWait() {
    }

    public static void untilDynamoDbAnswers(DynamoDbClient dynamo) {
        untilAnswers(() -> dynamo.listTables(r -> r.limit(1)), MAX_WAIT, StartupWait::sleep);
    }

    /** {@code step} debe poder repetirse: un fallo a medias lo vuelve a ejecutar entero. */
    public static void untilDynamoDbAccepts(Runnable step) {
        untilAnswers(step, MAX_WAIT, StartupWait::sleep);
    }

    static void untilAnswers(Runnable probe, Duration maxWait, LongConsumer sleeper) {
        long waited = 0;
        long delay = FIRST_DELAY_MS;
        while (true) {
            try {
                probe.run();
                return;
            } catch (SdkClientException e) {
                if (waited >= maxWait.toMillis()) {
                    throw e;
                }
                long pause = delay / 2 + ThreadLocalRandom.current().nextLong(delay / 2 + 1);
                log.atWarn().addKeyValue("retryInMs", pause).addKeyValue("waitedMs", waited)
                        .log("DynamoDB not reachable yet: " + e.getMessage());
                sleeper.accept(pause);
                waited += pause;
                delay = Math.min(delay * 2, MAX_DELAY_MS);
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for DynamoDB", e);
        }
    }
}
