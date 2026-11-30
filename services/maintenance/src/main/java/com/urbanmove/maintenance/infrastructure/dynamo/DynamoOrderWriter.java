package com.urbanmove.maintenance.infrastructure.dynamo;

import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.NOT_EXISTS;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.failed;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.key;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.put;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.EXPIRES_AT;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_PK;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_SK;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.PK;

import com.urbanmove.maintenance.application.ActiveOrderExistsException;
import com.urbanmove.maintenance.application.ConcurrentUpdateException;
import com.urbanmove.maintenance.application.DuplicateRequestException;
import com.urbanmove.maintenance.application.port.IdempotencyRecord;
import com.urbanmove.maintenance.application.port.MaintenanceOrderWriter;
import com.urbanmove.maintenance.application.port.OutgoingEvent;
import com.urbanmove.maintenance.domain.Identifiers.MaintenanceOrderId;
import com.urbanmove.maintenance.domain.MaintenanceOrder;
import com.urbanmove.maintenance.infrastructure.events.EventEnvelopes;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Adaptador DynamoDB del puerto de escritura: orden, bloqueo por vehículo, idempotencia y outbox en una transacción. */
public final class DynamoOrderWriter implements MaintenanceOrderWriter {
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);

    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;
    private final Clock clock;

    public DynamoOrderWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.envelopes = Objects.requireNonNull(envelopes);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void create(MaintenanceOrder order, IdempotencyRecord idempotency, List<OutgoingEvent> events) {
        String vehicleId = order.vehicleId().value();
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(put(table, OrderItems.toItem(order.snapshot(), 0), NOT_EXISTS, null));
        items.add(put(table, Map.of(PK, s(MaintenanceTable.vehicleLockKey(vehicleId)), "orderId", s(order.orderId().value())),
                NOT_EXISTS, null));
        items.add(put(table, idempotencyItem(idempotency), NOT_EXISTS, null));
        events.forEach(event -> items.add(put(table, outboxItem(event), null, null)));
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, 2)) {
                throw new DuplicateRequestException(idempotency.key());
            }
            if (failed(e, 1)) {
                throw new ActiveOrderExistsException(order.vehicleId(), activeOrderOf(vehicleId));
            }
            throw e;
        }
    }

    @Override
    public void update(MaintenanceOrder order, long expectedVersion, IdempotencyRecord idempotency,
                       List<OutgoingEvent> events) {
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(put(table, OrderItems.toItem(order.snapshot(), expectedVersion + 1), "rowVersion = :expected",
                Map.of(":expected", n(expectedVersion))));
        items.add(put(table, idempotencyItem(idempotency), NOT_EXISTS, null));
        if (!order.isActive()) {
            items.add(releaseVehicleLock(order));
        }
        events.forEach(event -> items.add(put(table, outboxItem(event), null, null)));
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, 1)) {
                throw new DuplicateRequestException(idempotency.key());
            }
            if (failed(e, 0)) {
                throw new ConcurrentUpdateException(order.orderId());
            }
            throw e;
        }
    }

    private TransactWriteItem releaseVehicleLock(MaintenanceOrder order) {
        return TransactWriteItem.builder().delete(d -> d.tableName(table)
                .key(key(MaintenanceTable.vehicleLockKey(order.vehicleId().value())))
                .conditionExpression(NOT_EXISTS + " OR orderId = :order")
                .expressionAttributeValues(Map.of(":order", s(order.orderId().value())))).build();
    }

    private MaintenanceOrderId activeOrderOf(String vehicleId) {
        Map<String, AttributeValue> lock = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(key(MaintenanceTable.vehicleLockKey(vehicleId)))).item();
        return lock == null || lock.isEmpty() ? null : new MaintenanceOrderId(lock.get("orderId").s());
    }

    private Map<String, AttributeValue> idempotencyItem(IdempotencyRecord record) {
        long expiresAt = clock.instant().plus(IDEMPOTENCY_TTL).getEpochSecond();
        return Map.of(
                PK, s(MaintenanceTable.idempotencyKey(record.key())),
                "operation", s(record.operation()),
                "orderId", s(record.orderId().value()),
                EXPIRES_AT, n(expiresAt));
    }

    private Map<String, AttributeValue> outboxItem(OutgoingEvent event) {
        String occurredAt = EventEnvelopes.timestamp(event.event().occurredAt());
        return Map.of(
                PK, s(MaintenanceTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(MaintenanceTable.OUTBOX_PARTITION),
                GSI1_SK, s(occurredAt + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(event.event().eventType()),
                "envelope", s(envelopes.toJson(event)));
    }
}
