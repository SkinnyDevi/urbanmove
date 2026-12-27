package com.urbanmove.profiles.infrastructure.out.persistence;

import static com.urbanmove.profiles.infrastructure.out.persistence.ProfileItems.STATUS_ACTIVE;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfileItems.n;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfileItems.s;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.PK;

import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import java.time.Instant;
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

/** Adaptador DynamoDB del puerto ProfileWriter con escrituras condicionales, transacción atómica y reintento ante TransactionConflict. */
public final class DynamoProfileWriter implements ProfileWriter {

    private static final Logger log = LoggerFactory.getLogger(DynamoProfileWriter.class);
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final String TRANSACTION_CONFLICT = "TransactionConflict";
    private static final int PROCESSED_TX_INDEX = 0;
    private static final int PROFILE_TX_INDEX = 1;
    private static final int DEFAULT_MAX_TX_CONFLICT_RETRIES = 3;
    private static final long MIN_CONFLICT_BACKOFF_MS = 20L;
    private static final long MAX_CONFLICT_BACKOFF_MS = 100L;

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final int maxTxConflictRetries;
    private final LongConsumer sleeper;

    public DynamoProfileWriter(DynamoDbClient dynamo, String tableName) {
        this(dynamo, tableName, DEFAULT_MAX_TX_CONFLICT_RETRIES, DynamoProfileWriter::sleep);
    }

    DynamoProfileWriter(
            DynamoDbClient dynamo, String tableName, int maxTxConflictRetries, LongConsumer sleeper) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        if (maxTxConflictRetries < 0) {
            throw new IllegalArgumentException("maxTxConflictRetries must be >= 0");
        }
        this.maxTxConflictRetries = maxTxConflictRetries;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
        try {
            dynamo.putItem(r -> r
                    .tableName(tableName)
                    .item(ProfileItems.toItem(updated))
                    .conditionExpression("version = :expected AND #status = :active")
                    .expressionAttributeNames(Map.of("#status", "status"))
                    .expressionAttributeValues(Map.of(
                            ":expected", n(expectedVersion),
                            ":active", s(STATUS_ACTIVE))));
            return new UpdateOutcome.Updated();
        } catch (ConditionalCheckFailedException failed) {
            return existsProfile(updated.userId())
                    ? new UpdateOutcome.ConcurrentUpdate()
                    : new UpdateOutcome.NotFound();
        }
    }

    @Override
    public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
        try {
            dynamo.putItem(r -> r
                    .tableName(tableName)
                    .item(ProfileItems.toItem(deleted))
                    .conditionExpression("version = :expected AND #status = :active")
                    .expressionAttributeNames(Map.of("#status", "status"))
                    .expressionAttributeValues(Map.of(
                            ":expected", n(expectedVersion),
                            ":active", s(STATUS_ACTIVE))));
            return new DeleteActiveOutcome.Deleted();
        } catch (ConditionalCheckFailedException failed) {
            return new DeleteActiveOutcome.ConcurrentUpdate();
        }
    }

    @Override
    public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
        try {
            dynamo.putItem(r -> r
                    .tableName(tableName)
                    .item(ProfileItems.toItem(tombstone))
                    .conditionExpression("attribute_not_exists(" + PK + ")"));
            return new CreateTombstoneOutcome.Created();
        } catch (ConditionalCheckFailedException failed) {
            return new CreateTombstoneOutcome.AlreadyExists();
        }
    }

    @Override
    public CreateFromEventOutcome createFromEvent(
            Profile.Active profile, UUID eventId, Instant processedAt) {
        TransactWriteItem processedPut = TransactWriteItem.builder()
                .put(p -> p.tableName(tableName)
                        .item(ProfileItems.processedEventItem(eventId, processedAt))
                        .conditionExpression("attribute_not_exists(" + PK + ")"))
                .build();
        TransactWriteItem profilePut = TransactWriteItem.builder()
                .put(p -> p.tableName(tableName)
                        .item(ProfileItems.toItem(profile))
                        .conditionExpression("attribute_not_exists(" + PK + ")"))
                .build();

        try {
            executeTransaction(List.of(processedPut, profilePut));
            return new CreateFromEventOutcome.Created();
        } catch (TransactionCanceledException e) {
            List<CancellationReason> reasons = e.cancellationReasons();
            if (isConditionFailed(reasons, PROCESSED_TX_INDEX)) {
                return new CreateFromEventOutcome.DuplicateEvent();
            }
            if (isConditionFailed(reasons, PROFILE_TX_INDEX)) {
                return new CreateFromEventOutcome.ProfileAlreadyExists();
            }
            throw e;
        }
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

    private boolean existsProfile(UserId userId) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r
                        .tableName(tableName)
                        .consistentRead(true)
                        .projectionExpression(PK)
                        .key(Map.of(PK, s(ProfilesTable.profileKey(userId)))))
                .item();
        return item != null && !item.isEmpty();
    }

    private static boolean hasTransactionConflict(List<CancellationReason> reasons) {
        if (reasons == null) {
            return false;
        }
        for (CancellationReason reason : reasons) {
            if (reason != null && TRANSACTION_CONFLICT.equals(reason.code())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConditionFailed(List<CancellationReason> reasons, int index) {
        return reasons != null
                && reasons.size() > index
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
