package com.urbanmove.acquisitions.infrastructure.dynamo;

import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.NOT_EXISTS;
import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.failed;
import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.put;
import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.EXPIRES_AT;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_PK;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_SK;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.PK;

import com.urbanmove.acquisitions.application.DuplicateRequestException;
import com.urbanmove.acquisitions.application.port.AcquisitionReader;
import com.urbanmove.acquisitions.application.port.AcquisitionWriter;
import com.urbanmove.acquisitions.application.port.IdempotencyRecord;
import com.urbanmove.acquisitions.application.port.IdempotencyStore;
import com.urbanmove.acquisitions.application.port.OutgoingEvent;
import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import com.urbanmove.acquisitions.infrastructure.events.EventEnvelopes;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Lectura y escritura transaccional de compras: compra, clave de idempotencia y eventos juntos. */
public final class DynamoAcquisitionRepository implements AcquisitionReader, AcquisitionWriter, IdempotencyStore {
    private static final Duration IDEMPOTENCY_TTL = Duration.ofDays(7);

    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;
    private final Clock clock;

    public DynamoAcquisitionRepository(DynamoDbClient dynamo, String table, EventEnvelopes envelopes, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.envelopes = Objects.requireNonNull(envelopes);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public Optional<Acquisition> findById(AcquisitionId id) {
        return get(AcquisitionTable.acquisitionKey(id.value())).map(AcquisitionItems::toAcquisition);
    }

    @Override
    public Optional<IdempotencyRecord> find(String key) {
        return get(AcquisitionTable.idempotencyKey(key)).map(item -> new IdempotencyRecord(key,
                item.get("fingerprint").s(), new AcquisitionId(item.get("acquisitionId").s())));
    }

    @Override
    public void create(Acquisition acquisition, IdempotencyRecord idempotency, List<OutgoingEvent> events) {
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(put(table, AcquisitionItems.toItem(acquisition), NOT_EXISTS, null));
        items.add(put(table, Map.of(PK, s(AcquisitionTable.idempotencyKey(idempotency.key())),
                "fingerprint", s(idempotency.fingerprint()),
                "acquisitionId", s(idempotency.acquisitionId().value()),
                EXPIRES_AT, n(clock.instant().plus(IDEMPOTENCY_TTL).getEpochSecond())), NOT_EXISTS, null));
        events.forEach(event -> items.add(put(table, outboxItem(event), null, null)));
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, 1)) {
                throw new DuplicateRequestException(idempotency.key());
            }
            throw e;
        }
    }

    private Map<String, AttributeValue> outboxItem(OutgoingEvent event) {
        return Map.of(PK, s(AcquisitionTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(AcquisitionTable.OUTBOX_PARTITION),
                GSI1_SK, s(EventEnvelopes.timestamp(event.event().occurredAt()) + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(event.event().eventType()),
                "envelope", s(envelopes.toJson(event)));
    }

    private Optional<Map<String, AttributeValue>> get(String key) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(Map.of(PK, s(key)))).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(item);
    }
}
