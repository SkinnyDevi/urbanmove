package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import java.time.Instant;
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

    /** Elemento `IDEMPOTENCY#`: petición ya aplicada, que DynamoDB borra al caducar. */
    record IdempotencyItem(Item item) {

        static IdempotencyItem of(IdempotencyRecord idempotency, Instant expiresAt) {
            return new IdempotencyItem(Item.of(ItemKey.ofIdempotency(idempotency.key()))
                    .with(Attribute.FINGERPRINT, idempotency.fingerprint())
                    .with(Attribute.INCIDENT_ID, idempotency.incidentId().value())
                    .with(Attribute.EXPIRES_AT, expiresAt.getEpochSecond()));
        }

        IdempotencyRecord toRecord(UUID key) {
            return item.read(stored -> new IdempotencyRecord(
                    key,
                    stored.text(Attribute.FINGERPRINT),
                    new IncidentId(stored.text(Attribute.INCIDENT_ID))));
        }
    }
}
