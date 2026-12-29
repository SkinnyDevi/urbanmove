package com.urbanmove.incidents.infrastructure.config;

import java.util.concurrent.CountDownLatch;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.ListTablesRequest;
import software.amazon.awssdk.services.dynamodb.model.ListTablesResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** DynamoDB que se queda atascado, sin atender interrupciones, tanto en las peticiones como en el relé. */
final class StuckDynamoDb implements DynamoDbClient {

    final CountDownLatch requestStuck = new CountDownLatch(1);
    final CountDownLatch relayStuck = new CountDownLatch(1);
    final CountDownLatch closed = new CountDownLatch(1);
    private final CountDownLatch requestReleased = new CountDownLatch(1);
    private final CountDownLatch relayReleased = new CountDownLatch(1);

    @Override
    public ListTablesResponse listTables(ListTablesRequest request) {
        return ListTablesResponse.builder().build();
    }

    @Override
    public GetItemResponse getItem(GetItemRequest request) {
        requestStuck.countDown();
        waitIgnoringInterruptions(requestReleased);
        return GetItemResponse.builder().build();
    }

    @Override
    public QueryResponse query(QueryRequest request) {
        relayStuck.countDown();
        waitIgnoringInterruptions(relayReleased);
        return QueryResponse.builder().build();
    }

    void releaseRequest() {
        requestReleased.countDown();
    }

    /** Antes de arrancar, hace que el relé no llegue a atascarse. */
    void releaseRelay() {
        relayReleased.countDown();
    }

    private static void waitIgnoringInterruptions(CountDownLatch released) {
        boolean finished = false;
        while (!finished) {
            try {
                released.await();
                finished = true;
            } catch (InterruptedException ignored) {
                finished = false;
            }
        }
    }

    @Override
    public String serviceName() {
        return SERVICE_NAME;
    }

    @Override
    public void close() {
        closed.countDown();
    }
}
