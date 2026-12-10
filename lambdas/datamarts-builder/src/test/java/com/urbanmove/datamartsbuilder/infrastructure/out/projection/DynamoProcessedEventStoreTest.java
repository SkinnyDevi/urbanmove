package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DynamoProcessedEventStoreTest {

    @Test
    void writesConditionalDedupItemAndReturnsFalseOnDuplicate() {
        List<PutItemRequest> requests = new ArrayList<>();
        DynamoDbClient client = stubDynamo(requests, Mode.SUCCESS_THEN_DUPLICATE);
        DynamoProcessedEventStore store = new DynamoProcessedEventStore(client, "urbanmove-analytics", 30);

        Instant now = Instant.parse("2026-11-09T10:00:00Z");
        assertTrue(store.markIfNew("evt-123", "corr-123", now));
        assertFalse(store.markIfNew("evt-123", "corr-123", now));

        assertEquals(2, requests.size());
        PutItemRequest first = requests.getFirst();
        assertEquals("urbanmove-analytics", first.tableName());
        assertEquals("DMB_PROCESSED#evt-123", first.item().get(AnalyticsTable.PK).s());
        assertEquals("EVENT", first.item().get(AnalyticsTable.SK).s());
        assertEquals("evt-123", first.item().get(AnalyticsTable.EVENT_ID).s());
        assertEquals("corr-123", first.item().get(AnalyticsTable.CORRELATION_ID).s());
        assertEquals("attribute_not_exists(pk) AND attribute_not_exists(sk)", first.conditionExpression());
    }

    @Test
    void throwsStorageUnavailableWhenDynamoFails() {
        DynamoDbClient client = stubDynamo(new ArrayList<>(), Mode.FAIL);
        DynamoProcessedEventStore store = new DynamoProcessedEventStore(client, "urbanmove-analytics", 30);

        assertThrows(
                StorageUnavailableException.class,
                () -> store.markIfNew("evt-999", "corr-999", Instant.parse("2026-11-09T10:00:00Z")));
    }

    private enum Mode {
        SUCCESS_THEN_DUPLICATE,
        FAIL
    }

    private static DynamoDbClient stubDynamo(List<PutItemRequest> requests, Mode mode) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[]{DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("putItem".equals(method.getName())) {
                        PutItemRequest req = (PutItemRequest) args[0];
                        requests.add(req);
                        if (mode == Mode.FAIL) {
                            throw SdkClientException.create("DynamoDB unavailable");
                        }
                        if (requests.size() > 1) {
                            throw ConditionalCheckFailedException.builder().message("Duplicate").build();
                        }
                        return PutItemResponse.builder().build();
                    }
                    if ("close".equals(method.getName())) {
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
