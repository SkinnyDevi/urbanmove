package com.urbanmove.identity.infrastructure.out.persistence.transaction;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.ACTIVE_ADMINS_KEY;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.ACTIVE_ADMIN_COUNT;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.EXPIRES_AT;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.OUTBOX_PARTITION;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.n;
import static com.urbanmove.identity.infrastructure.out.persistence.item.AttributeValues.s;

import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.identity.infrastructure.out.persistence.IdentityTable;
import com.urbanmove.identity.infrastructure.out.persistence.item.UserItems;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

/** Ítems de las transacciones de `identity`: cuenta, candado de correo, idempotencia, outbox y contador de admins. */
public final class TransactionItems {

    public static final String ACTIVE_VERSION_CONDITION =
            "attribute_exists(" + PK + ") AND version = :expected AND #status = :active";

    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String ABSENT_CONDITION = "attribute_not_exists(" + PK + ")";

    private final String table;
    private final EventEnvelopes envelopes;
    private final Clock clock;

    public TransactionItems(String table, EventEnvelopes envelopes, Clock clock) {
        this.table = Objects.requireNonNull(table, "table");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public TransactWriteItem insertAccount(ActiveAccount account) {
        return insert(UserItems.toItem(account));
    }

    /** Sustituye una cuenta que debe seguir `ACTIVE` y en la versión esperada. */
    public TransactWriteItem replaceActive(UserAccount updated, long expectedVersion) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table)
                        .item(UserItems.toItem(updated))
                        .conditionExpression(ACTIVE_VERSION_CONDITION)
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(":expected", n(expectedVersion), ":active", s("ACTIVE"))))
                .build();
    }

    /** Candado de unicidad del correo. */
    public TransactWriteItem lockEmail(EmailAddress email, UserId owner) {
        return insert(Map.of(PK, s(IdentityTable.emailKey(email.value())), "userId", s(owner.value())));
    }

    /** Nunca borra el candado que otra cuenta haya tomado sobre el mismo correo. */
    public TransactWriteItem releaseEmail(EmailAddress email, UserId owner) {
        return TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(IdentityTable.emailKey(email.value()))))
                        .conditionExpression("userId = :userId")
                        .expressionAttributeValues(Map.of(":userId", s(owner.value()))))
                .build();
    }

    public TransactWriteItem idempotency(UUID key, IdempotencyStore.IdempotencyRecord idempotencyRecord) {
        return insert(Map.of(
                PK, s(IdentityTable.idempotencyKey(key.toString())),
                "operation", s(idempotencyRecord.operation()),
                "fingerprint", s(idempotencyRecord.fingerprint()),
                "resourceId", s(idempotencyRecord.resourceId().value()),
                EXPIRES_AT, n(clock.instant().plus(IDEMPOTENCY_TTL).getEpochSecond())));
    }

    public TransactWriteItem outbox(EventDispatcher.OutgoingEvent event) {
        String occurredAt = EventEnvelopes.timestamp(event.event().occurredAt());
        Map<String, AttributeValue> item = Map.of(
                PK, s(IdentityTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(OUTBOX_PARTITION),
                GSI1_SK, s(occurredAt + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(EventEnvelopes.eventType(event.event())),
                "correlationId", s(event.correlationId().toString()),
                "envelope", s(envelopes.toJson(event)));
        return TransactWriteItem.builder().put(p -> p.tableName(table).item(item)).build();
    }

    public TransactWriteItem countOneMoreAdmin() {
        return TransactWriteItem.builder()
                .update(u -> u.tableName(table)
                        .key(Map.of(PK, s(ACTIVE_ADMINS_KEY)))
                        .updateExpression("SET " + ACTIVE_ADMIN_COUNT
                                + " = if_not_exists(" + ACTIVE_ADMIN_COUNT + ", :zero) + :one")
                        .expressionAttributeValues(Map.of(":zero", n(0), ":one", n(1))))
                .build();
    }

    /** Falla si solo queda un administrador activo. */
    public TransactWriteItem countOneLessAdmin() {
        return TransactWriteItem.builder()
                .update(u -> u.tableName(table)
                        .key(Map.of(PK, s(ACTIVE_ADMINS_KEY)))
                        .updateExpression("SET " + ACTIVE_ADMIN_COUNT + " = " + ACTIVE_ADMIN_COUNT + " - :one")
                        .conditionExpression(ACTIVE_ADMIN_COUNT + " > :one")
                        .expressionAttributeValues(Map.of(":one", n(1))))
                .build();
    }

    private TransactWriteItem insert(Map<String, AttributeValue> item) {
        return TransactWriteItem.builder()
                .put(p -> p.tableName(table).item(item).conditionExpression(ABSENT_CONDITION))
                .build();
    }
}
