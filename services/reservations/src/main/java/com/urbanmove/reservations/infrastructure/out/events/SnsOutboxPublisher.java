package com.urbanmove.reservations.infrastructure.out.events;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.OUTBOX_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;

/** Publica en SNS los eventos registrados en el outbox de DynamoDB y reintenta los pendientes cada 5 s. */
public final class SnsOutboxPublisher implements EventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(SnsOutboxPublisher.class);
    private static final int PAGE_SIZE = 25;

    private final DynamoDbClient dynamo;
    private final SnsClient sns;
    private final String table;
    private final String topicArn;

    public SnsOutboxPublisher(DynamoDbClient dynamo, SnsClient sns, String table, String topicArn) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.sns = Objects.requireNonNull(sns, "sns");
        this.table = Objects.requireNonNull(table, "table");
        this.topicArn = Objects.requireNonNull(topicArn, "topicArn");
    }

    @Override
    public void dispatch(List<OutgoingEvent> events) {
        dispatchInternal(events, null);
    }

    @Override
    public void dispatchBestEffort(List<OutgoingEvent> events) {
        dispatchInternal(events, AwsClients.SWEEP_DISPATCH_CALL_TIMEOUT);
    }

    private void dispatchInternal(List<OutgoingEvent> events, Duration perCallTimeout) {
        for (OutgoingEvent event : events) {
            try {
                Map<String, AttributeValue> item = dynamo.getItem(r -> {
                            r.tableName(table)
                                    .consistentRead(true)
                                    .key(Map.of(
                                            PK,
                                            AttributeValue.fromS(ReservationsTable.outboxKey(
                                                    event.eventId().toString()))));
                            if (perCallTimeout != null) {
                                r.overrideConfiguration(c -> c.apiCallTimeout(perCallTimeout)
                                        .apiCallAttemptTimeout(perCallTimeout));
                            }
                        })
                        .item();
                if (item != null && !item.isEmpty()) {
                    publish(item, perCallTimeout);
                }
            } catch (SdkException e) {
                log.atWarn()
                        .addKeyValue("eventId", event.eventId().toString())
                        .addKeyValue("error", e.getClass().getSimpleName())
                        .addKeyValue("reason", e.getMessage())
                        .log("Event not published yet, it will be retried");
            }
        }
    }

    public int relayPending() {
        int published = 0;
        Map<String, AttributeValue> startKey = null;
        do {
            Map<String, AttributeValue> from = startKey;
            QueryResponse response = dynamo.query(r -> r.tableName(table)
                    .indexName(GSI1)
                    .keyConditionExpression(GSI1_PK + " = :outbox")
                    .expressionAttributeValues(Map.of(":outbox", AttributeValue.fromS(OUTBOX_PARTITION)))
                    .limit(PAGE_SIZE)
                    .exclusiveStartKey(from));
            for (Map<String, AttributeValue> item : response.items()) {
                if (publish(item)) {
                    published++;
                }
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
        if (published > 0) {
            log.atInfo().addKeyValue("published", published).log("Pending events relayed");
        }
        return published;
    }

    public void start(ScheduledExecutorService scheduler, int intervalSeconds) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                relayPending();
            } catch (RuntimeException e) {
                log.atWarn()
                        .addKeyValue("error", e.getClass().getSimpleName())
                        .addKeyValue("reason", e.getMessage())
                        .log("Outbox relay failed, will retry");
            }
        }, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private boolean publish(Map<String, AttributeValue> item) {
        return publish(item, null);
    }

    private boolean publish(Map<String, AttributeValue> item, Duration perCallTimeout) {
        String eventId = item.get("eventId").s();
        String eventType = item.get("eventType").s();
        String envelope = item.get("envelope").s();
        String previousCorrelation = MDC.get(JsonLogEncoder.CORRELATION_ID);
        AttributeValue correlationAttr = item.get("correlationId");
        if (correlationAttr != null && correlationAttr.s() != null && !correlationAttr.s().isBlank()) {
            MDC.put(JsonLogEncoder.CORRELATION_ID, correlationAttr.s());
        }
        try {
            String messageId = sns.publish(r -> {
                        r.topicArn(topicArn)
                                .message(envelope)
                                .messageAttributes(Map.of(
                                        "eventType",
                                        MessageAttributeValue.builder()
                                                .dataType("String")
                                                .stringValue(eventType)
                                                .build()));
                        if (perCallTimeout != null) {
                            r.overrideConfiguration(c -> c.apiCallTimeout(perCallTimeout)
                                    .apiCallAttemptTimeout(perCallTimeout));
                        }
                    })
                    .messageId();
            dynamo.deleteItem(r -> {
                r.tableName(table).key(Map.of(PK, item.get(PK)));
                if (perCallTimeout != null) {
                    r.overrideConfiguration(c -> c.apiCallTimeout(perCallTimeout)
                            .apiCallAttemptTimeout(perCallTimeout));
                }
            });
            log.atInfo()
                    .addKeyValue("eventId", eventId)
                    .addKeyValue("eventType", eventType)
                    .addKeyValue("snsMessageId", messageId)
                    .log("Event published");
            return true;
        } catch (SdkException e) {
            log.atWarn()
                    .addKeyValue("eventId", eventId)
                    .addKeyValue("eventType", eventType)
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Event not published yet, it will be retried");
            return false;
        } finally {
            if (previousCorrelation == null) {
                MDC.remove(JsonLogEncoder.CORRELATION_ID);
            } else {
                MDC.put(JsonLogEncoder.CORRELATION_ID, previousCorrelation);
            }
        }
    }
}
