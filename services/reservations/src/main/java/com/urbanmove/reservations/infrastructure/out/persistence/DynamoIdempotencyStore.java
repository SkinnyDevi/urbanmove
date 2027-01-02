package com.urbanmove.reservations.infrastructure.out.persistence;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.requiredString;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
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
                        .key(Map.of(PK, s(ReservationsTable.idempotencyKey(idempotencyKey.toString())))))
                .item();
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new IdempotencyRecord(
                requiredString(item, "operation"),
                requiredString(item, "fingerprint"),
                new ReservationId(requiredString(item, "resourceId"))));
    }
}
