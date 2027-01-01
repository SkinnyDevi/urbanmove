package com.urbanmove.reservations.infrastructure.health.probe;

import com.urbanmove.reservations.infrastructure.health.HealthCheck;
import com.urbanmove.reservations.infrastructure.health.ProbeResult;
import java.time.Duration;
import java.util.Objects;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Comprobación no crítica de que la cola SQS de reservas responde. */
public final class SqsHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final SqsClient sqs;
    private final String queueUrl;

    public SqsHealthCheck(SqsClient sqs, String queueUrl) {
        this.sqs = Objects.requireNonNull(sqs, "sqs");
        this.queueUrl = Objects.requireNonNull(queueUrl, "queueUrl");
    }

    @Override
    public String name() {
        return "sqs";
    }

    @Override
    public boolean critical() {
        return false;
    }

    @Override
    public ProbeResult check() {
        try {
            sqs.getQueueAttributes(r -> r.queueUrl(queueUrl)
                    .overrideConfiguration(c -> c
                            .apiCallAttemptTimeout(PROBE_TIMEOUT)
                            .apiCallTimeout(PROBE_TIMEOUT)));
            return new ProbeResult.Up();
        } catch (SdkException e) {
            String message = e.getMessage();
            return new ProbeResult.Down(
                    message == null || message.isBlank() ? e.getClass().getSimpleName() : message);
        }
    }
}
