package com.urbanmove.reservations.infrastructure.out.persistence.transaction;

import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.EXPIRES_AT;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.GSI1_SK;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.OUTBOX_PARTITION;
import static com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable.PK;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.reservations.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import com.urbanmove.reservations.infrastructure.out.persistence.item.ReservationItems;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

/** Ítems que comparten las transacciones de `reservations`: altas, cierre, candados, idempotencia y outbox. */
public final class TransactionItems {

    public static final String ACTIVE_VERSION_CONDITION =
            "attribute_exists(" + PK + ") AND #status = :active AND version = :expected";

    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String ABSENT_CONDITION = "attribute_not_exists(" + PK + ")";
    private static final String HOLD_DELETE_CONDITION =
            "attribute_not_exists(" + PK + ") OR reservationId = :resId";

    private final String table;
    private final EventEnvelopes envelopes;

    public TransactionItems(String table, EventEnvelopes envelopes) {
        this.table = Objects.requireNonNull(table, "table");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes");
    }

    public TransactWriteItem insert(Map<String, AttributeValue> item) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table).item(item).conditionExpression(ABSENT_CONDITION))
                .build();
    }

    public TransactWriteItem requireAbsent(String pk) {
        return TransactWriteItem.builder()
                .conditionCheck(c -> c.tableName(table)
                        .key(Map.of(PK, s(pk)))
                        .conditionExpression(ABSENT_CONDITION))
                .build();
    }

    /** Sustituye la reserva `ACTIVE` por su estado final con bloqueo optimista; el ítem nuevo ya no lleva `gsi1`. */
    public TransactWriteItem closeActive(Reservation closed, long expectedVersion) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(ReservationItems.toItem(closed))
                        .conditionExpression(ACTIVE_VERSION_CONDITION)
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(":active", s("ACTIVE"), ":expected", n(expectedVersion))))
                .build();
    }

    public TransactWriteItem releaseVehicleHold(Reservation closed) {
        return deleteHold(ReservationsTable.vehicleHoldKey(closed.vehicleId().value()), closed);
    }

    public TransactWriteItem releaseUserHold(Reservation closed) {
        return deleteHold(ReservationsTable.userHoldKey(closed.userId().value()), closed);
    }

    /** Nunca borra el candado que otra reserva posterior haya tomado sobre la misma clave. */
    private TransactWriteItem deleteHold(String holdPk, Reservation owner) {
        return TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(holdPk)))
                        .conditionExpression(HOLD_DELETE_CONDITION)
                        .expressionAttributeValues(Map.of(":resId", s(owner.reservationId().value()))))
                .build();
    }

    public TransactWriteItem idempotency(UUID key, IdempotencyStore.IdempotencyRecord record, Instant now) {
        return insert(Map.of(
                PK, s(ReservationsTable.idempotencyKey(key.toString())),
                "operation", s(record.operation()),
                "fingerprint", s(record.fingerprint()),
                "resourceId", s(record.resourceId().value()),
                EXPIRES_AT, n(now.plus(IDEMPOTENCY_TTL).getEpochSecond())));
    }

    public TransactWriteItem outbox(EventDispatcher.OutgoingEvent event) {
        String occurredAt = EventEnvelopes.timestamp(event.event().occurredAt());
        return insert(Map.of(
                PK, s(ReservationsTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(OUTBOX_PARTITION),
                GSI1_SK, s(occurredAt + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(EventEnvelopes.eventType(event.event())),
                "correlationId", s(event.correlationId().toString()),
                "envelope", s(envelopes.toJson(event))));
    }
}
