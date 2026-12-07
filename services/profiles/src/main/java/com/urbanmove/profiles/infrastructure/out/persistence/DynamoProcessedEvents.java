package com.urbanmove.profiles.infrastructure.out.persistence;

import static com.urbanmove.profiles.infrastructure.out.persistence.ProfileItems.s;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.PK;

import com.urbanmove.profiles.architecture.ports.out.persistence.ProcessedEvents;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

/** Adaptador DynamoDB del puerto ProcessedEvents con lectura consistente y TTL de 30 días. */
public final class DynamoProcessedEvents implements ProcessedEvents {

    private final DynamoDbClient dynamo;
    private final String tableName;

    public DynamoProcessedEvents(DynamoDbClient dynamo, String tableName) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public boolean exists(UUID eventId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r
                        .tableName(tableName)
                        .consistentRead(true)
                        .key(Map.of(PK, s(ProfilesTable.processedKey(eventId)))))
                .item();
        return item != null && !item.isEmpty();
    }

    @Override
    public MarkOutcome markProcessed(UUID eventId, Instant processedAt) {
        try {
            dynamo.putItem(r -> r
                    .tableName(tableName)
                    .item(ProfileItems.processedEventItem(eventId, processedAt))
                    .conditionExpression("attribute_not_exists(" + PK + ")"));
            return MarkOutcome.MARKED;
        } catch (ConditionalCheckFailedException duplicate) {
            return MarkOutcome.DUPLICATE;
        }
    }
}
