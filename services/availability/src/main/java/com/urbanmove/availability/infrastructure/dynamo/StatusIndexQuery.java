package com.urbanmove.availability.infrastructure.dynamo;

import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1_PK;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1_SK;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.PK;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.s;

import com.urbanmove.availability.domain.VehicleStatus;
import com.urbanmove.availability.domain.VehicleType;
import com.urbanmove.availability.domain.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Consulta del índice gsi1: vehículos en un estado, opcionalmente de una zona y un tipo, a partir de un cursor. */
final class StatusIndexQuery {
    private static final int MAX_PAGE = 500;

    private final DynamoDbClient dynamo;
    private final String table;

    StatusIndexQuery(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    List<Map<String, AttributeValue>> run(VehicleStatus status, ZoneId zoneId, VehicleType vehicleType,
                                          String after, int wanted) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":status", s(AvailabilityTable.statusKey(status.name())));
        String keyCondition = GSI1_PK + " = :status";
        String filter = null;
        if (zoneId != null) {
            String prefix = zoneId.value() + "#" + (vehicleType == null ? "" : vehicleType.name() + "#");
            keyCondition += " AND begins_with(" + GSI1_SK + ", :prefix)";
            values.put(":prefix", s(prefix));
        } else if (vehicleType != null) {
            filter = "vehicleType = :type";
            values.put(":type", s(vehicleType.name()));
        }
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = after == null ? null : startKey(status, after);
        do {
            QueryRequest.Builder request = QueryRequest.builder().tableName(table).indexName(GSI1)
                    .keyConditionExpression(keyCondition).expressionAttributeValues(values)
                    .limit(Math.min(wanted, MAX_PAGE)).exclusiveStartKey(startKey);
            if (filter != null) {
                request.filterExpression(filter);
            }
            QueryResponse response = dynamo.query(request.build());
            items.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey() : null;
        } while (startKey != null && items.size() < wanted);
        return items.size() > wanted ? items.subList(0, wanted) : items;
    }

    private static Map<String, AttributeValue> startKey(VehicleStatus status, String after) {
        return Map.of(
                PK, s(AvailabilityTable.vehicleKey(after.substring(after.lastIndexOf('#') + 1))),
                GSI1_PK, s(AvailabilityTable.statusKey(status.name())),
                GSI1_SK, s(after));
    }
}
