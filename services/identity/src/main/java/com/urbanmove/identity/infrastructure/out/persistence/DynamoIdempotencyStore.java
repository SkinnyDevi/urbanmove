package com.urbanmove.identity.infrastructure.out.persistence;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.UserItems.s;

import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB para consultar registros persistidos de Idempotency-Key. */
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
                .key(Map.of(PK, s(IdentityTable.idempotencyKey(idempotencyKey.toString())))))
                .item();
        if (item == null || item.isEmpty()) {
            return new Lookup.NotFound<>();
        }
        return new Lookup.Found<>(new IdempotencyRecord(
                requiredString(item, "operation"),
                requiredString(item, "fingerprint"),
                new UserId(requiredString(item, "resourceId"))));
    }

    private static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + name + "' in idempotency record");
        }
        return value.s();
    }
}
