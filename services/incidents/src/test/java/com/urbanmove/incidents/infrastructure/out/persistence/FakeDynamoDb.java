package com.urbanmove.incidents.infrastructure.out.persistence;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;

/** Cliente DynamoDB que provoca lo que LocalStack no: conflictos entre transacciones e índices atrasados. */
class FakeDynamoDb implements DynamoDbClient {

    final List<TransactWriteItemsRequest> transactions = new ArrayList<>();
    final List<GetItemRequest> reads = new ArrayList<>();
    final List<QueryRequest> queries = new ArrayList<>();
    private final Deque<RuntimeException> failures = new ArrayDeque<>();
    private final Map<String, Deque<List<Item>>> batches = new HashMap<>();
    private final Map<Map<String, AttributeValue>, Item> items = new HashMap<>();

    /** Las siguientes transacciones fallan así, en orden; las que vengan después se confirman. */
    void failTransactionsWith(List<? extends RuntimeException> exceptions) {
        failures.addAll(exceptions);
    }

    void put(Item item) {
        items.put(Map.of("pk", item.values().get("pk")), item);
    }

    /** Añade un lote al resultado de consultar la partición. */
    void addBatch(IndexPartition partition, Item... batch) {
        batches.computeIfAbsent(partition.value(), ignored -> new ArrayDeque<>()).add(List.of(batch));
    }

    @Override
    public TransactWriteItemsResponse transactWriteItems(TransactWriteItemsRequest request) {
        transactions.add(request);
        if (!failures.isEmpty()) {
            throw failures.poll();
        }
        return TransactWriteItemsResponse.builder().build();
    }

    @Override
    public GetItemResponse getItem(GetItemRequest request) {
        reads.add(request);
        GetItemResponse.Builder response = GetItemResponse.builder();
        if (items.containsKey(request.key())) {
            response.item(items.get(request.key()).values());
        }
        return response.build();
    }

    @Override
    public QueryResponse query(QueryRequest request) {
        queries.add(request);
        String partition = request.expressionAttributeValues().get(":" + request.indexName() + "pk").s();
        Deque<List<Item>> pending = batches.getOrDefault(partition, new ArrayDeque<>());
        QueryResponse.Builder response = QueryResponse.builder().items(List.of());
        if (!pending.isEmpty()) {
            response.items(pending.poll().stream().map(Item::values).toList());
        }
        if (!pending.isEmpty()) {
            response.lastEvaluatedKey(Map.of("pk", AttributeValue.fromS("next")));
        }
        return response.build();
    }

    @Override
    public String serviceName() {
        return SERVICE_NAME;
    }

    @Override
    public void close() {
        transactions.clear();
    }
}
