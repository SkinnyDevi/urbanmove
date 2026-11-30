package com.urbanmove.maintenance.infrastructure.dynamo;

import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.key;

import com.urbanmove.maintenance.application.port.IdempotencyRecord;
import com.urbanmove.maintenance.application.port.IdempotencyStore;
import com.urbanmove.maintenance.domain.Identifiers.MaintenanceOrderId;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto de idempotencia: qué orden produjo cada Idempotency-Key ya usada. */
public final class DynamoIdempotencyStore implements IdempotencyStore {
    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoIdempotencyStore(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public Optional<IdempotencyRecord> find(String idempotencyKey) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(key(MaintenanceTable.idempotencyKey(idempotencyKey)))).item();
        if (item == null || item.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new IdempotencyRecord(idempotencyKey, item.get("operation").s(),
                new MaintenanceOrderId(item.get("orderId").s())));
    }
}
