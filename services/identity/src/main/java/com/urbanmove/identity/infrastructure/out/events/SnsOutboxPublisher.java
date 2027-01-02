package com.urbanmove.identity.infrastructure.out.events;

import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.infrastructure.logging.CorrelationScope;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;

/** Publica en SNS los eventos del outbox; los que fallan se quedan en él para el relé. */
public final class SnsOutboxPublisher implements EventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(SnsOutboxPublisher.class);

    private final OutboxStore outbox;
    private final SnsClient sns;
    private final String topicArn;

    public SnsOutboxPublisher(OutboxStore outbox, SnsClient sns, String topicArn) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.sns = Objects.requireNonNull(sns, "sns");
        this.topicArn = Objects.requireNonNull(topicArn, "topicArn");
    }

    @Override
    public void dispatch(List<OutgoingEvent> events) {
        for (OutgoingEvent event : events) {
            try {
                outbox.find(event.eventId()).ifPresent(this::publish);
            } catch (SdkException e) {
                logStillPending(event.eventId().toString(), EventEnvelopes.eventType(event.event()), e);
            }
        }
    }

    /** {@code false} si sigue pendiente. */
    boolean publish(OutboxEntry entry) {
        try (CorrelationScope _ = CorrelationScope.open(entry.correlationId())) {
            return sendAndRemove(entry);
        }
    }

    private boolean sendAndRemove(OutboxEntry entry) {
        try {
            String messageId = send(entry);
            outbox.remove(entry);
            log.atInfo()
                    .addKeyValue("eventId", entry.eventId())
                    .addKeyValue("eventType", entry.eventType())
                    .addKeyValue("snsMessageId", messageId)
                    .log("Event published");
            return true;
        } catch (SdkException e) {
            logStillPending(entry.eventId(), entry.eventType(), e);
            return false;
        }
    }

    private String send(OutboxEntry entry) {
        MessageAttributeValue type = MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(entry.eventType())
                .build();
        return sns.publish(r -> r.topicArn(topicArn)
                        .message(entry.envelope())
                        .messageAttributes(Map.of("eventType", type)))
                .messageId();
    }

    private static void logStillPending(String eventId, String eventType, SdkException e) {
        log.atWarn()
                .addKeyValue("eventId", eventId)
                .addKeyValue("eventType", eventType)
                .addKeyValue("error", e.getClass().getSimpleName())
                .addKeyValue("reason", e.getMessage())
                .log("Event not published yet, it will be retried");
    }
}
