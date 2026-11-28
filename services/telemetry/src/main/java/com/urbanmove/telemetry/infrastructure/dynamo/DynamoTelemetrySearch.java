package com.urbanmove.telemetry.infrastructure.dynamo;

import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_PK;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_SK;

import com.urbanmove.telemetry.application.port.TelemetryPage;
import com.urbanmove.telemetry.application.port.TelemetryQuery;
import com.urbanmove.telemetry.application.port.TelemetrySearch;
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

/** Vehículos de una zona ordenados por batería: una consulta al índice ZONE#zona con clave batería#vehículo. */
public final class DynamoTelemetrySearch implements TelemetrySearch {
    private static final Pattern CURSOR = Pattern.compile("^\\d{3}#veh-[a-z0-9-]+$");

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoTelemetrySearch(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public TelemetryPage search(TelemetryQuery query) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":zone", s(TelemetryTable.zoneKey(query.zoneId().value())));
        String condition = GSI1_PK + " = :zone";
        String after = decode(query.cursor());
        if (after != null && query.batteryBelow() != null) {
            condition += " AND " + GSI1_SK + " BETWEEN :after AND :upper";
            values.put(":after", s(after));
            values.put(":upper", s(String.format("%03d", query.batteryBelow() - 1) + "$"));
        } else if (after != null) {
            condition += " AND " + GSI1_SK + " > :after";
            values.put(":after", s(after));
        } else if (query.batteryBelow() != null) {
            condition += " AND " + GSI1_SK + " < :below";
            values.put(":below", s(String.format("%03d", query.batteryBelow())));
        }
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        int wanted = query.limit() + 1;
        do {
            QueryResponse response = dynamo.query(QueryRequest.builder().tableName(table).indexName(GSI1)
                    .keyConditionExpression(condition).expressionAttributeValues(values)
                    .limit(wanted).exclusiveStartKey(startKey).build());
            response.items().stream().filter(item -> !item.get(GSI1_SK).s().equals(after)).forEach(items::add);
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey() : null;
        } while (startKey != null && items.size() < wanted);
        boolean more = items.size() > query.limit();
        List<Map<String, AttributeValue>> page = more ? items.subList(0, query.limit()) : items;
        String next = more ? encode(page.get(page.size() - 1).get(GSI1_SK).s()) : null;
        return new TelemetryPage(page.stream().map(TelemetryItems::toTelemetry).toList(), next);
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
