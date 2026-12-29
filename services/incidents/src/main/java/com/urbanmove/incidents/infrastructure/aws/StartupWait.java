package com.urbanmove.incidents.infrastructure.aws;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongUnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;

/** Espera a que AWS responda al arrancar, con pausas exponenciales y jitter hasta un plazo total. */
public record StartupWait(Duration limit, Duration firstPause, Duration longestPause, LongUnaryOperator jitter) {

    private static final Logger log = LoggerFactory.getLogger(StartupWait.class);
    private static final int FIRST_SERVER_ERROR = 500;

    public static StartupWait standard() {
        return new StartupWait(
                Duration.ofMinutes(2),
                Duration.ofMillis(500),
                Duration.ofSeconds(5),
                longest -> ThreadLocalRandom.current().nextLong(longest + 1));
    }

    /** Repite la llamada mientras falle por algo temporal; al agotar el plazo lanza el último fallo. */
    public void untilItSucceeds(Runnable call) {
        long start = System.nanoTime();
        Duration longest = firstPause;
        while (true) {
            try {
                call.run();
                return;
            } catch (SdkException failure) {
                Duration left = limit.minusNanos(System.nanoTime() - start);
                if (!isTemporary(failure) || !left.isPositive()) {
                    throw failure;
                }
                pause(shorterOf(Duration.ofMillis(jitter.applyAsLong(longest.toMillis())), left), failure);
                longest = shorterOf(longest.multipliedBy(2), longestPause);
            }
        }
    }

    /** AWS no llegó a responder, falló por dentro o pidió ir más despacio. */
    private static boolean isTemporary(SdkException failure) {
        return !(failure instanceof AwsServiceException reply)
                || reply.statusCode() >= FIRST_SERVER_ERROR
                || reply.isThrottlingException();
    }

    private static Duration shorterOf(Duration one, Duration other) {
        return one.compareTo(other) < 0 ? one : other;
    }

    private static void pause(Duration pause, SdkException failure) {
        log.atWarn()
                .addKeyValue("reason", failure.toString())
                .addKeyValue("retryInMs", pause.toMillis())
                .log("AWS is not available yet");
        try {
            Thread.sleep(pause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for AWS", interrupted);
        }
    }
}
