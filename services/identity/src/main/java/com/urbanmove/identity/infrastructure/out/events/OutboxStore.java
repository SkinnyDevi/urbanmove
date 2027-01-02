package com.urbanmove.identity.infrastructure.out.events;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.OUTBOX_PARTITION;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;

import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Lectura y borrado de los ítems `OUTBOX#`; los escribe la transacción que guarda la cuenta. */
public final class OutboxStore {

    private static final int PAGE_SIZE = 25;

    private final DynamoDbClient dynamo;
    private final String table;

    public OutboxStore(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    /** Vacío si el relé ya lo publicó y lo borró. */
    public Optional<OutboxEntry> find(UUID eventId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table)
                        .consistentRead(true)
                        .key(keyOf(IdentityTable.outboxKey(eventId.toString()))))
                .item();
        return item.isEmpty() ? Optional.empty() : Optional.of(toEntry(item));
    }

    /** Del más antiguo al más reciente; cada página se pide al llegar a ella. */
    public Stream<OutboxEntry> pending() {
        return dynamo.queryPaginator(r -> r.tableName(table)
                        .indexName(GSI1)
                        .keyConditionExpression(GSI1_PK + " = :outbox")
                        .expressionAttributeValues(Map.of(":outbox", AttributeValue.fromS(OUTBOX_PARTITION)))
                        .limit(PAGE_SIZE))
                .items()
                .stream()
                .map(OutboxStore::toEntry);
    }

    public void remove(OutboxEntry entry) {
        dynamo.deleteItem(r -> r.tableName(table).key(keyOf(entry.pk())));
    }

    private static Map<String, AttributeValue> keyOf(String pk) {
        return Map.of(PK, AttributeValue.fromS(pk));
    }

    private static OutboxEntry toEntry(Map<String, AttributeValue> item) {
        return new OutboxEntry(
                item.get(PK).s(),
                item.get("eventId").s(),
                item.get("eventType").s(),
                correlationOf(item),
                item.get("envelope").s());
    }

    /** Solo se usa en los logs: un valor ausente o inválido no debe impedir que el evento se publique. */
    private static Optional<UUID> correlationOf(Map<String, AttributeValue> item) {
        try {
            return Optional.ofNullable(item.get("correlationId")).map(AttributeValue::s).map(UUID::fromString);
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }
}
