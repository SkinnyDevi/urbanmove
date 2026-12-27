package com.urbanmove.relocationengine.infrastructure.out.events;

import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.relocationengine.architecture.ports.out.events.HotspotEventPublisher;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;

import java.util.Map;
import java.util.Objects;

/** SNS publisher emitting {@code DemandHotspotDetected} envelopes with the {@code eventType} filter attribute. */
public final class SnsHotspotEventPublisher implements HotspotEventPublisher {

    private final SnsClient snsClient;
    private final String topicArn;
    private final EventEnvelopeSerializer serializer;

    public SnsHotspotEventPublisher(
            SnsClient snsClient,
            String topicArn,
            EventEnvelopeSerializer serializer) {
        this.snsClient = Objects.requireNonNull(snsClient, "snsClient");
        this.topicArn = Objects.requireNonNull(topicArn, "topicArn");
        this.serializer = Objects.requireNonNull(serializer, "serializer");
    }

    @Override
    public void publish(DemandHotspotEvent event) {
        Objects.requireNonNull(event, "event");
        String messageBody = serializer.serialize(event);
        MessageAttributeValue eventTypeAttribute = MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(event.eventType())
                .build();

        PublishRequest request = PublishRequest.builder()
                .topicArn(topicArn)
                .message(messageBody)
                .messageAttributes(Map.of("eventType", eventTypeAttribute))
                .build();

        try {
            snsClient.publish(request);
        } catch (SdkException sdkException) {
            throw new StorageUnavailableException(
                    "SNS publish failed for event " + event.eventId(), sdkException);
        }
    }
}
