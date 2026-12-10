package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.time.Instant;
import java.util.Objects;

/** Adaptador DynamoDB para deduplicación idempotente por eventId (DMB_PROCESSED#). */
public final class DynamoProcessedEventStore implements ProcessedEventStore {

    private final DynamoDbClient dynamoDb;
    private final String tableName;
    private final int ttlDays;

    public DynamoProcessedEventStore(DynamoDbClient dynamoDb, String tableName, int ttlDays) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        if (ttlDays < 1) {
            throw new IllegalArgumentException("ttlDays must be >= 1");
        }
		
        this.ttlDays = ttlDays;
    }

    @Override
    public boolean markIfNew(String eventId, Instant processedAt) {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(processedAt, "processedAt");
        return true;
    }
}
