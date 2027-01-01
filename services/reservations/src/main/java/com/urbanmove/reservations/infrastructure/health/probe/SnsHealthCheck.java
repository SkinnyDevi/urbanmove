package com.urbanmove.reservations.infrastructure.health.probe;

import com.urbanmove.reservations.infrastructure.health.HealthCheck;
import com.urbanmove.reservations.infrastructure.health.ProbeResult;
import java.time.Duration;
import java.util.Objects;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;

/** Comprobación no crítica de que el tópico SNS de eventos responde (protegido por outbox). */
public final class SnsHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final SnsClient sns;
    private final String topicArn;

    public SnsHealthCheck(SnsClient sns, String topicArn) {
        this.sns = Objects.requireNonNull(sns, "sns");
        this.topicArn = Objects.requireNonNull(topicArn, "topicArn");
    }

    @Override
    public String name() {
        return "sns";
    }

    @Override
    public boolean critical() {
        return false;
    }

    @Override
    public ProbeResult check() {
        try {
            sns.getTopicAttributes(r -> r.topicArn(topicArn)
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
