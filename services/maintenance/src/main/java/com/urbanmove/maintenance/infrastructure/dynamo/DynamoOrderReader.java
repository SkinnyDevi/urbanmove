package com.urbanmove.maintenance.infrastructure.dynamo;

import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.key;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_PK;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_SK;

import com.urbanmove.maintenance.application.port.MaintenanceOrderReader;
import com.urbanmove.maintenance.application.port.OrderPage;
import com.urbanmove.maintenance.application.port.OrderSearch;
import com.urbanmove.maintenance.domain.Identifiers.MaintenanceOrderId;
import com.urbanmove.maintenance.domain.MaintenanceOrder;
import com.urbanmove.maintenance.domain.MaintenanceOrderStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Adaptador DynamoDB del puerto de lectura: una orden por id y la bandeja por estados, de la más antigua a la más nueva. */
public final class DynamoOrderReader implements MaintenanceOrderReader {
    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoOrderReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public Optional<MaintenanceOrder> findById(MaintenanceOrderId id) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(key(MaintenanceTable.orderKey(id.value())))).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(OrderItems.toOrder(item));
    }

    @Override
    public OrderPage search(OrderSearch search) {
        String after = OrderCursor.decode(search.cursor());
        List<Map<String, AttributeValue>> found = new ArrayList<>();
        for (MaintenanceOrderStatus status : search.statuses()) {
            found.addAll(queryStatus(status, search, after, search.limit() + 1));
        }
        found.sort(Comparator.comparing(item -> item.get(GSI1_SK).s()));
        boolean more = found.size() > search.limit();
        List<Map<String, AttributeValue>> page = more ? found.subList(0, search.limit()) : found;
        String next = more ? OrderCursor.encode(page.get(page.size() - 1).get(GSI1_SK).s()) : null;
        return new OrderPage(page.stream().map(OrderItems::toOrder).toList(), next);
    }

    private List<Map<String, AttributeValue>> queryStatus(MaintenanceOrderStatus status, OrderSearch search,
                                                          String after, int wanted) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":status", s(OrderItems.statusPartition(status)));
        String keyCondition = GSI1_PK + " = :status";
        if (after != null) {
            keyCondition += " AND " + GSI1_SK + " > :after";
            values.put(":after", s(after));
        }
        String filter = filterFor(search, values);
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryRequest.Builder request = QueryRequest.builder().tableName(table).indexName(GSI1)
                    .keyConditionExpression(keyCondition).expressionAttributeValues(values)
                    .limit(wanted).exclusiveStartKey(startKey);
            if (!filter.isEmpty()) {
                request.filterExpression(filter);
            }
            QueryResponse response = dynamo.query(request.build());
            items.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey() : null;
        } while (startKey != null && items.size() < wanted);
        return items.size() > wanted ? items.subList(0, wanted) : items;
    }

    private static String filterFor(OrderSearch search, Map<String, AttributeValue> values) {
        StringJoiner filter = new StringJoiner(" AND ");
        if (search.zoneId() != null) {
            filter.add("zoneId = :zone");
            values.put(":zone", s(search.zoneId().value()));
        }
        if (search.vehicleId() != null) {
            filter.add("vehicleId = :vehicle");
            values.put(":vehicle", s(search.vehicleId().value()));
        }
        if (search.technicianId() != null) {
            filter.add("technicianId = :tech");
            values.put(":tech", s(search.technicianId().value()));
        }
        return filter.toString();
    }
}
