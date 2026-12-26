package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/** Adaptador DynamoDB para deduplicación idempotente por eventId (DMB_PROCESSED#). */
public final class DynamoProcessedEventStore implements ProcessedEventStore {

    private static final Logger log = LoggerFactory.getLogger(DynamoProcessedEventStore.class);

    private final DynamoDbClient dynamoDb;
    private final String tableName;
    private final int ttlDays;

    public DynamoProcessedEventStore(DynamoDbClient dynamoDb, String tableName, int ttlDays) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        if (ttlDays < 1)
            throw new IllegalArgumentException("ttlDays must be >= 1");
		
        this.ttlDays = ttlDays;
    }

    @Override
    public boolean markIfNew(String eventId, String correlationId, Instant processedAt) {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(processedAt, "processedAt");

        long expiresAtEpoch = processedAt.plus(Duration.ofDays(ttlDays)).getEpochSecond();
        Map<String, AttributeValue> item = Map.of(
                AnalyticsTable.PK, AttributeValue.fromS(AnalyticsTable.processedPk(eventId)),
                AnalyticsTable.SK, AttributeValue.fromS(AnalyticsTable.EVENT_SK),
                AnalyticsTable.EVENT_ID, AttributeValue.fromS(eventId),
                AnalyticsTable.CORRELATION_ID, AttributeValue.fromS(correlationId),
                AnalyticsTable.PROCESSED_AT, AttributeValue.fromS(processedAt.toString()),
                AnalyticsTable.EXPIRES_AT, AttributeValue.fromN(Long.toString(expiresAtEpoch)));

        PutItemRequest request = PutItemRequest.builder()
                .tableName(tableName)
                .item(item)
                .conditionExpression(
                        "attribute_not_exists(" + AnalyticsTable.PK + ") AND attribute_not_exists("
                                + AnalyticsTable.SK + ")")
                .build();

        try {
            dynamoDb.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException duplicate) {
            log.atInfo()
                    .addKeyValue("eventId", eventId)
                    .addKeyValue("correlationId", correlationId)
                    .log("Duplicate event ignored");
            return false;
        } catch (SdkException exception) {
            throw new StorageUnavailableException("DynamoDB putItem failed for event " + eventId, exception);
        }
    }
}
