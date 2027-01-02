package com.urbanmove.reservations.infrastructure.out.events;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.OUTBOX_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.infrastructure.aws.AwsClients;
import com.urbanmove.reservations.infrastructure.logging.JsonLogEncoder;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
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
    /** Sin plazo propio: rigen los del cliente AWS. */
    private static final AwsRequestOverrideConfiguration CLIENT_TIMEOUTS =
            AwsRequestOverrideConfiguration.builder().build();
    private static final AwsRequestOverrideConfiguration SWEEP_TIMEOUTS = AwsRequestOverrideConfiguration.builder()
            .apiCallTimeout(AwsClients.SWEEP_DISPATCH_CALL_TIMEOUT)
            .apiCallAttemptTimeout(AwsClients.SWEEP_DISPATCH_CALL_TIMEOUT)
            .build();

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
        dispatchInternal(events, CLIENT_TIMEOUTS);
    }

    @Override
    public void dispatchBestEffort(List<OutgoingEvent> events) {
        dispatchInternal(events, SWEEP_TIMEOUTS);
    }

    private void dispatchInternal(List<OutgoingEvent> events, AwsRequestOverrideConfiguration timeouts) {
        for (OutgoingEvent event : events) {
            try {
                Map<String, AttributeValue> item = load(event.eventId(), timeouts);
                if (item != null && !item.isEmpty()) {
                    publish(item, timeouts);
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

    private Map<String, AttributeValue> load(UUID eventId, AwsRequestOverrideConfiguration timeouts) {
        String key = ReservationsTable.outboxKey(eventId.toString());
        return dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, AttributeValue.fromS(key)))
                        .overrideConfiguration(timeouts))
                .item();
    }

    public int relayPending() {
        int published = 0;
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse page = pendingAfter(startKey);
            for (Map<String, AttributeValue> item : page.items()) {
                if (publish(item, CLIENT_TIMEOUTS)) {
                    published++;
                }
            }
            startKey = page.lastEvaluatedKey();
        } while (!startKey.isEmpty());
        if (published > 0) {
            log.atInfo().addKeyValue("published", published).log("Pending events relayed");
        }
        return published;
    }

    private QueryResponse pendingAfter(Map<String, AttributeValue> startKey) {
        return dynamo.query(r -> r.tableName(table)
                .indexName(GSI1)
                .keyConditionExpression(GSI1_PK + " = :outbox")
                .expressionAttributeValues(Map.of(":outbox", AttributeValue.fromS(OUTBOX_PARTITION)))
                .limit(PAGE_SIZE)
                .exclusiveStartKey(startKey));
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

    private boolean publish(Map<String, AttributeValue> item, AwsRequestOverrideConfiguration timeouts) {
        String eventId = item.get("eventId").s();
        String eventType = item.get("eventType").s();
        String envelope = item.get("envelope").s();
        String previousCorrelation = bindCorrelation(item.get("correlationId"));
        try {
            String messageId = send(envelope, eventType, timeouts);
            delete(item.get(PK), timeouts);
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
            restoreCorrelation(previousCorrelation);
        }
    }

    private String send(String envelope, String eventType, AwsRequestOverrideConfiguration timeouts) {
        MessageAttributeValue type = MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(eventType)
                .build();
        return sns.publish(r -> r.topicArn(topicArn)
                        .message(envelope)
                        .messageAttributes(Map.of("eventType", type))
                        .overrideConfiguration(timeouts))
                .messageId();
    }

    private void delete(AttributeValue key, AwsRequestOverrideConfiguration timeouts) {
        dynamo.deleteItem(r -> r.tableName(table).key(Map.of(PK, key)).overrideConfiguration(timeouts));
    }

    /** Devuelve la correlación que había, para restaurarla después de publicar. */
    private static String bindCorrelation(AttributeValue correlation) {
        String previous = MDC.get(JsonLogEncoder.CORRELATION_ID);
        if (correlation != null && correlation.s() != null && !correlation.s().isBlank()) {
            MDC.put(JsonLogEncoder.CORRELATION_ID, correlation.s());
        }
        return previous;
    }

    private static void restoreCorrelation(String previousCorrelation) {
        if (previousCorrelation == null) {
            MDC.remove(JsonLogEncoder.CORRELATION_ID);
        } else {
            MDC.put(JsonLogEncoder.CORRELATION_ID, previousCorrelation);
        }
    }
}
