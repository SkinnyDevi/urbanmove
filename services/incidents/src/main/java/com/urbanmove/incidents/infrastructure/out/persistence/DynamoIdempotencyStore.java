package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptador DynamoDB de lectura de las claves de idempotencia. */
public final class DynamoIdempotencyStore implements IdempotencyStore {

    private final ItemReader items;

    public DynamoIdempotencyStore(DynamoDbClient dynamo, String table) {
        this.items = new ItemReader(dynamo, table);
    }

    @Override
    public Lookup<IdempotencyRecord> find(UUID key) {
        return switch (items.find(ItemKey.ofIdempotency(key))) {
            case Lookup.Found<Item>(var item) -> new Lookup.Found<>(new IdempotencyItem(item).toRecord(key));
            case Lookup.NotFound<Item> ignored -> new Lookup.NotFound<>();
        };
    }
}
