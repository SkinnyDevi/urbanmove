package com.urbanmove.availability.infrastructure.dynamo;

import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.key;

import com.urbanmove.availability.application.port.ProcessedEvents;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del consumidor idempotente: si un eventId ya se procesó (item PROCESSED#eventId). */
public final class DynamoProcessedEvents implements ProcessedEvents {
    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoProcessedEvents(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public boolean isProcessed(UUID eventId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(key(AvailabilityTable.processedKey(eventId.toString())))).item();
        return item != null && !item.isEmpty();
    }
}
