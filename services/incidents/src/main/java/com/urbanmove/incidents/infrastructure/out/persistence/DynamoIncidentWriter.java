package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Pending;
import com.urbanmove.incidents.architecture.ports.out.persistence.IdempotencyStore.IdempotencyRecord;
import com.urbanmove.incidents.architecture.ports.out.persistence.IncidentWriter;
import com.urbanmove.incidents.infrastructure.out.persistence.TableWrites.GuardedWrite;
import com.urbanmove.incidents.infrastructure.out.persistence.TransactionRunner.RetryPause;
import com.urbanmove.incidents.infrastructure.out.persistence.TransactionRunner.TransactionResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Adaptador DynamoDB que guarda incidencia, relé y clave de idempotencia en una sola transacción. */
public final class DynamoIncidentWriter implements IncidentWriter {

    private static final Duration KEY_LIFETIME = Duration.ofHours(24);

    private final TransactionRunner transactions;
    private final TableWrites writes;
    private final Clock clock;

    public DynamoIncidentWriter(DynamoDbClient dynamo, String table, Clock clock) {
        this(new TransactionRunner(dynamo, RetryPause::sleepThread), table, clock);
    }

    DynamoIncidentWriter(TransactionRunner transactions, String table, Clock clock) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.writes = new TableWrites(Objects.requireNonNull(table, "table"));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public CreateResult create(Open incident, IdempotencyRecord idempotency) {
        return switch (transactions.run(creationOf(incident, idempotency))) {
            case TransactionResult.Committed ignored -> new Saved();
            case TransactionResult.Contended ignored -> new TransientConflict();
            case TransactionResult.GuardFailed(var guard, var cause) -> switch (guard) {
                case UNUSED_KEY -> new KeyAlreadyUsed();
                case NEW_INCIDENT, EXPECTED_VERSION, UNCONDITIONAL -> throw cause;
            };
        };
    }

    @Override
    public UpdateResult update(Incident incident, long expectedVersion, IdempotencyRecord idempotency) {
        List<GuardedWrite> transaction = List.of(
                writes.useKey(idempotency, keyExpiration()),
                writes.replaceIncident(incident, expectedVersion),
                writes.syncRelay(incident));
        return switch (transactions.run(transaction)) {
            case TransactionResult.Committed ignored -> new Saved();
            case TransactionResult.Contended ignored -> new TransientConflict();
            case TransactionResult.GuardFailed(var guard, var cause) -> switch (guard) {
                case UNUSED_KEY -> new KeyAlreadyUsed();
                case EXPECTED_VERSION -> new VersionConflict();
                case NEW_INCIDENT, UNCONDITIONAL -> throw cause;
            };
        };
    }

    private List<GuardedWrite> creationOf(Open incident, IdempotencyRecord idempotency) {
        List<GuardedWrite> transaction = new ArrayList<>();
        transaction.add(writes.useKey(idempotency, keyExpiration()));
        transaction.add(writes.createIncident(incident));
        if (incident.relay() instanceof Pending pending) {
            transaction.add(writes.enqueueRelay(incident.report().incidentId(), pending));
        }
        return transaction;
    }

    private Instant keyExpiration() {
        return clock.instant().plus(KEY_LIFETIME);
    }
}
