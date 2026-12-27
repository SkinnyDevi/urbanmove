package com.urbanmove.identity.infrastructure.out.persistence;

import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.ACTIVE_ADMINS_KEY;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.ACTIVE_ADMIN_COUNT;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.EXPIRES_AT;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_PK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.GSI1_SK;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.OUTBOX_PARTITION;
import static com.urbanmove.identity.infrastructure.out.persistence.IdentityTable.PK;
import static com.urbanmove.identity.infrastructure.out.persistence.UserItems.n;
import static com.urbanmove.identity.infrastructure.out.persistence.UserItems.s;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionConflictException;

/** Adaptador DynamoDB transaccional para altas, roles, bajas lógicas, outbox y contador de admins. */
public final class DynamoUserWriter implements UserWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoUserWriter.class);
    private static final Duration IDEMPOTENCY_TTL = Duration.ofHours(24);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final String TRANSACTION_CONFLICT = "TransactionConflict";
    private static final int DEFAULT_MAX_TX_CONFLICT_RETRIES = 3;
    private static final long MIN_CONFLICT_BACKOFF_MS = 20L;
    private static final long MAX_CONFLICT_BACKOFF_MS = 100L;

    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;
    private final Clock clock;
    private final int maxTxConflictRetries;
    private final LongConsumer sleeper;

    public DynamoUserWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes, Clock clock) {
        this(dynamo, table, envelopes, clock, DEFAULT_MAX_TX_CONFLICT_RETRIES, DynamoUserWriter::sleep);
    }

    DynamoUserWriter(
            DynamoDbClient dynamo,
            String table,
            EventEnvelopes envelopes,
            Clock clock,
            int maxTxConflictRetries,
            LongConsumer sleeper) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
        this.envelopes = Objects.requireNonNull(envelopes, "envelopes");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (maxTxConflictRetries < 0) {
            throw new IllegalArgumentException("maxTxConflictRetries must be >= 0");
        }
        this.maxTxConflictRetries = maxTxConflictRetries;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public CreateRegistrationOutcome createWithRegistration(
            UserAccount.Active account,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events) {
        List<TransactWriteItem> items = new ArrayList<>();
        // Índice 0: USER#
        items.add(put(UserItems.toItem(account), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 1: EMAIL# (candado de unicidad de correo)
        items.add(put(emailLockItem(account.email(), account.userId()), "attribute_not_exists(" + PK + ")", null, null));
        // Índice 2: IDEMPOTENCY# (con TTL 24h)
        items.add(put(idempotencyItem(idempotencyKey, idempotencyRecord), "attribute_not_exists(" + PK + ")", null, null));
        // Índices 3+: OUTBOX#
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), null, null, null));
        }
        if (account.roles().contains(Role.ADMIN)) {
            items.add(incrementActiveAdmins());
        }

        try {
            executeTransaction(items);
            return new CreateRegistrationOutcome.Created();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            // Comprobar IDEMPOTENCY# (índice 2) ANTES que EMAIL# (índice 1) para reintentos concurrentes idénticos.
            if (failed(reasons, 2)) {
                return new CreateRegistrationOutcome.IdempotencyKeyConflict();
            }
            if (failed(reasons, 1)) {
                return new CreateRegistrationOutcome.EmailConflict();
            }
            throw e;
        }
    }

    @Override
    public CreateSeededOutcome createSeeded(
            UserAccount.Active account, List<EventDispatcher.OutgoingEvent> events) {
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(put(UserItems.toItem(account), "attribute_not_exists(" + PK + ")", null, null));
        items.add(put(emailLockItem(account.email(), account.userId()), "attribute_not_exists(" + PK + ")", null, null));
        for (EventDispatcher.OutgoingEvent event : events) {
            items.add(put(outboxItem(event), null, null, null));
        }
        if (account.roles().contains(Role.ADMIN)) {
            items.add(incrementActiveAdmins());
        }

        try {
            executeTransaction(items);
            return new CreateSeededOutcome.Created();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0) || failed(reasons, 1)) {
                return new CreateSeededOutcome.AlreadyExists();
            }
            throw e;
        }
    }

    @Override
    public UpdateRolesOutcome updateRoles(
            UserAccount.Active updatedAccount, RoleSet previousRoles, long expectedVersion) {
        boolean hadAdmin = previousRoles.contains(Role.ADMIN);
        boolean hasAdmin = updatedAccount.roles().contains(Role.ADMIN);

        if (hadAdmin == hasAdmin) {
            try {
                dynamo.putItem(r -> r.tableName(table)
                        .item(UserItems.toItem(updatedAccount))
                        .conditionExpression("attribute_exists(" + PK + ") AND version = :expected AND #status = :active")
                        .expressionAttributeNames(Map.of("#status", "status"))
                        .expressionAttributeValues(Map.of(
                                ":expected", n(expectedVersion),
                                ":active", s("ACTIVE"))));
                return new UpdateRolesOutcome.Updated();
            } catch (ConditionalCheckFailedException e) {
                return userExists(updatedAccount.userId())
                        ? new UpdateRolesOutcome.ConcurrentUpdate()
                        : new UpdateRolesOutcome.NotFound();
            } catch (TransactionConflictException e) {
                return new UpdateRolesOutcome.ConcurrentUpdate();
            }
        }

        TransactWriteItem updateUser = put(
                UserItems.toItem(updatedAccount),
                "attribute_exists(" + PK + ") AND version = :expected AND #status = :active",
                Map.of("#status", "status"),
                Map.of(":expected", n(expectedVersion), ":active", s("ACTIVE")));
        TransactWriteItem updateAdminCounter = hasAdmin
                ? incrementActiveAdmins()
                : decrementActiveAdminsGuarded();

        try {
            executeTransaction(List.of(updateUser, updateAdminCounter));
            return new UpdateRolesOutcome.Updated();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0)) {
                return userExists(updatedAccount.userId())
                        ? new UpdateRolesOutcome.ConcurrentUpdate()
                        : new UpdateRolesOutcome.NotFound();
            }
            if (!hasAdmin && failed(reasons, 1)) {
                return new UpdateRolesOutcome.LastAdminConflict();
            }
            throw e;
        }
    }

    @Override
    public DeleteAccountOutcome deleteAccount(
            UserAccount.Deleted deletedAccount, EmailAddress releasedEmail, long expectedVersion) {
        boolean isAdmin = deletedAccount.roles().contains(Role.ADMIN);
        TransactWriteItem updateUser = put(
                UserItems.toItem(deletedAccount),
                "attribute_exists(" + PK + ") AND version = :expected AND #status = :active",
                Map.of("#status", "status"),
                Map.of(":expected", n(expectedVersion), ":active", s("ACTIVE")));

        TransactWriteItem deleteEmailLock = TransactWriteItem.builder()
                .delete(d -> d.tableName(table)
                        .key(Map.of(PK, s(IdentityTable.emailKey(releasedEmail.value()))))
                        .conditionExpression("userId = :userId")
                        .expressionAttributeValues(Map.of(":userId", s(deletedAccount.userId().value()))))
                .build();

        List<TransactWriteItem> items = new ArrayList<>(isAdmin ? 3 : 2);
        items.add(updateUser);
        items.add(deleteEmailLock);
        if (isAdmin) {
            items.add(decrementActiveAdminsGuarded());
        }

        try {
            executeTransaction(items);
            return new DeleteAccountOutcome.Deleted();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (failed(reasons, 0) || failed(reasons, 1)) {
                return userExists(deletedAccount.userId())
                        ? new DeleteAccountOutcome.ConcurrentUpdate()
                        : new DeleteAccountOutcome.NotFound();
            }
            if (isAdmin && failed(reasons, 2)) {
                return new DeleteAccountOutcome.LastAdminConflict();
            }
            throw e;
        }
    }

    private TransactWriteItem incrementActiveAdmins() {
        return TransactWriteItem.builder()
                .update(u -> u.tableName(table)
                        .key(Map.of(PK, s(ACTIVE_ADMINS_KEY)))
                        .updateExpression(
                                "SET " + ACTIVE_ADMIN_COUNT + " = if_not_exists(" + ACTIVE_ADMIN_COUNT + ", :zero) + :one")
                        .expressionAttributeValues(Map.of(":zero", n(0), ":one", n(1))))
                .build();
    }

    private TransactWriteItem decrementActiveAdminsGuarded() {
        return TransactWriteItem.builder()
                .update(u -> u.tableName(table)
                        .key(Map.of(PK, s(ACTIVE_ADMINS_KEY)))
                        .updateExpression("SET " + ACTIVE_ADMIN_COUNT + " = " + ACTIVE_ADMIN_COUNT + " - :one")
                        .conditionExpression(ACTIVE_ADMIN_COUNT + " > :one")
                        .expressionAttributeValues(Map.of(":one", n(1))))
                .build();
    }

    private void executeTransaction(List<TransactWriteItem> items) {
        for (int attempt = 0; ; attempt++) {
            try {
                dynamo.transactWriteItems(r -> r.transactItems(items));
                return;
            } catch (TransactionCanceledException e) {
                if (hasTransactionConflict(e.cancellationReasons()) && attempt < maxTxConflictRetries) {
                    long backoffMs = ThreadLocalRandom.current()
                            .nextLong(MIN_CONFLICT_BACKOFF_MS, MAX_CONFLICT_BACKOFF_MS + 1);
                    log.atWarn()
                            .addKeyValue("attempt", attempt + 1)
                            .addKeyValue("retryInMs", backoffMs)
                            .log("DynamoDB transaction conflict, retrying");
                    sleeper.accept(backoffMs);
                    continue;
                }
                throw e;
            }
        }
    }

    private boolean userExists(UserId userId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table)
                .consistentRead(true)
                .key(Map.of(PK, s(IdentityTable.userKey(userId.value())))))
                .item();
        return item != null && !item.isEmpty();
    }

    private Map<String, AttributeValue> emailLockItem(EmailAddress email, UserId userId) {
        return Map.of(
                PK, s(IdentityTable.emailKey(email.value())),
                "userId", s(userId.value()));
    }

    private Map<String, AttributeValue> idempotencyItem(
            UUID idempotencyKey, IdempotencyStore.IdempotencyRecord record) {
        long expiresAt = clock.instant().plus(IDEMPOTENCY_TTL).getEpochSecond();
        return Map.of(
                PK, s(IdentityTable.idempotencyKey(idempotencyKey.toString())),
                "operation", s(record.operation()),
                "fingerprint", s(record.fingerprint()),
                "resourceId", s(record.resourceId().value()),
                EXPIRES_AT, n(expiresAt));
    }

    private Map<String, AttributeValue> outboxItem(EventDispatcher.OutgoingEvent event) {
        String occurredAt = EventEnvelopes.timestamp(event.event().occurredAt());
        return Map.of(
                PK, s(IdentityTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(OUTBOX_PARTITION),
                GSI1_SK, s(occurredAt + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(EventEnvelopes.eventType(event.event())),
                "correlationId", s(event.correlationId().toString()),
                "envelope", s(envelopes.toJson(event)));
    }

    private TransactWriteItem put(
            Map<String, AttributeValue> item,
            String condition,
            Map<String, String> names,
            Map<String, AttributeValue> values) {
        return TransactWriteItem.builder().put(p -> {
            p.tableName(table).item(item);
            if (condition != null) {
                p.conditionExpression(condition);
            }
            if (names != null) {
                p.expressionAttributeNames(names);
            }
            if (values != null) {
                p.expressionAttributeValues(values);
            }
        }).build();
    }

    private static boolean hasTransactionConflict(List<CancellationReason> reasons) {
        return reasons != null
                && reasons.stream().anyMatch(reason -> TRANSACTION_CONFLICT.equals(reason.code()));
    }

    private static boolean failed(List<CancellationReason> reasons, int index) {
        return reasons != null && reasons.size() > index
                && CONDITIONAL_CHECK_FAILED.equals(reasons.get(index).code());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying DynamoDB transaction", e);
        }
    }
}
