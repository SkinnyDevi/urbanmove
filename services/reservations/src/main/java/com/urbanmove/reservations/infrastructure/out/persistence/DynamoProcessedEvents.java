package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationItems.s;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;

import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

/** Adaptador DynamoDB del puerto ProcessedEvents (`PROCESSED#<eventId>` sin TTL, lectura consistente). */
public final class DynamoProcessedEvents implements ProcessedEvents {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoProcessedEvents(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public boolean exists(UUID eventId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(ReservationsTable.processedKey(eventId.toString())))))
                .item();
        return item != null && !item.isEmpty();
    }

    @Override
    public MarkOutcome markProcessed(UUID eventId, String eventType, Instant processedAt) {
        try {
            dynamo.putItem(r -> r.tableName(table)
                    .item(ReservationItems.processedEventItem(eventId, eventType, processedAt))
                    .conditionExpression("attribute_not_exists(" + PK + ")"));
            return MarkOutcome.MARKED;
        } catch (ConditionalCheckFailedException duplicate) {
            return MarkOutcome.DUPLICATE;
        }
    }
}
