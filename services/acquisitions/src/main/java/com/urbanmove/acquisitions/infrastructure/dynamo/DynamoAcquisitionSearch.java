package com.urbanmove.acquisitions.infrastructure.dynamo;

import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_PK;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_SK;

import com.urbanmove.acquisitions.application.port.AcquisitionPage;
import com.urbanmove.acquisitions.application.port.AcquisitionSearch;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Listado de compras: el índice por fecha de registro, de la más reciente a la más antigua. */
public final class DynamoAcquisitionSearch implements AcquisitionSearch {
    private static final Pattern CURSOR = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z#acq-[a-z0-9-]+$");

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoAcquisitionSearch(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public AcquisitionPage search(int limit, String cursor) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":all", s(AcquisitionTable.ACQUISITIONS_PARTITION));
        String condition = GSI1_PK + " = :all";
        String before = decode(cursor);
        if (before != null) {
            condition += " AND " + GSI1_SK + " < :before";
            values.put(":before", s(before));
        }
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryResponse response = dynamo.query(QueryRequest.builder().tableName(table).indexName(GSI1)
                    .keyConditionExpression(condition).expressionAttributeValues(values).scanIndexForward(false)
                    .limit(limit + 1).exclusiveStartKey(startKey).build());
            items.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey() : null;
        } while (startKey != null && items.size() <= limit);
        boolean more = items.size() > limit;
        List<Map<String, AttributeValue>> page = more ? items.subList(0, limit) : items;
        String next = more ? encode(page.get(page.size() - 1).get(GSI1_SK).s()) : null;
        return new AcquisitionPage(page.stream().map(AcquisitionItems::toAcquisition).toList(), next);
    }

    private static String encode(String sortKey) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sortKey.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String sortKey = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (CURSOR.matcher(sortKey).matches()) {
                return sortKey;
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new IllegalArgumentException("Invalid cursor");
    }
}
