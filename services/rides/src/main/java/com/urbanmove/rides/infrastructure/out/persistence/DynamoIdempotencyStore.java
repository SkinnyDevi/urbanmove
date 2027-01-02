package com.urbanmove.rides.infrastructure.out.persistence;

import static com.urbanmove.rides.infrastructure.out.persistence.RidesTable.PK;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.requiredString;
import static com.urbanmove.rides.infrastructure.out.persistence.item.RideItems.s;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB consistente para consultar registros de `Idempotency-Key`. */
public final class DynamoIdempotencyStore implements IdempotencyStore {

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoIdempotencyStore(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    @Override
    public Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(Map.of(PK, s(RidesTable.idempotencyKey(idempotencyKey.toString())))))
                .item();
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new IdempotencyRecord(
                requiredString(item, "operation"),
                requiredString(item, "fingerprint"),
                new RideId(requiredString(item, "resourceId"))));
    }
}
