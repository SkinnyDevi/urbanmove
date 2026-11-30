package com.urbanmove.analyticsingestion.infrastructure.aws;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import com.urbanmove.analyticsingestion.application.StorageUnavailableException;
import com.urbanmove.analyticsingestion.application.port.ProcessedEventStore;
import com.urbanmove.analyticsingestion.domain.EventEnvelope;

/** Almacén idempotente en DynamoDB con escritura condicional attribute_not_exists(pk). */
public final class DynamoProcessedEventStore implements ProcessedEventStore {
    private final DynamoDbClient dynamo;
    private final String tableName;
    private final int ttlDays;

    public DynamoProcessedEventStore(DynamoDbClient dynamo, String tableName, int ttlDays) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        if (ttlDays < 1) {
            throw new IllegalArgumentException("ttlDays must be at least 1");
        }
        this.ttlDays = ttlDays;
    }

    @Override
    public boolean tryClaim(UUID eventId, String correlationId, Instant claimedAt) {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(claimedAt, "claimedAt");

        long expiresAtEpoch = claimedAt.plus(Duration.ofDays(ttlDays)).getEpochSecond();
        Map<String, AttributeValue> item = Map.of(
                DedupTable.PK, AttributeValue.fromS(DedupTable.processedKey(eventId)),
                DedupTable.EVENT_ID, AttributeValue.fromS(eventId.toString()),
                DedupTable.CORRELATION_ID, AttributeValue.fromS(correlationId),
                DedupTable.PROCESSED_AT, AttributeValue.fromS(EventEnvelope.UTC_ISO_MILLIS.format(claimedAt)),
                DedupTable.EXPIRES_AT, AttributeValue.fromN(Long.toString(expiresAtEpoch)));

        PutItemRequest request = PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .conditionExpression("attribute_not_exists(" + DedupTable.PK + ")")
                .build();
        try {
            dynamo.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException duplicate) {
            return false;
        } catch (SdkException e) {
            throw new StorageUnavailableException("DynamoDB putItem failed for event " + eventId, e);
        }
    }

    @Override
    public void releaseClaim(UUID eventId) {
        Objects.requireNonNull(eventId, "eventId");
        DeleteItemRequest request = DeleteItemRequest.builder()
                .tableName(tableName)
                .key(Map.of(DedupTable.PK, AttributeValue.fromS(DedupTable.processedKey(eventId))))
                .build();
        try {
            dynamo.deleteItem(request);
        } catch (SdkException e) {
            throw new StorageUnavailableException("DynamoDB deleteItem failed for event " + eventId, e);
        }
    }
}
