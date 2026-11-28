package com.urbanmove.telemetry.infrastructure.dynamo;

import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.NOT_EXISTS;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.failed;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.put;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.putVersioned;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.EXPIRES_AT;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.PK;

import com.urbanmove.telemetry.application.ConcurrentUpdateException;
import com.urbanmove.telemetry.application.DuplicateEventException;
import com.urbanmove.telemetry.application.EventMetadata;
import com.urbanmove.telemetry.application.EventOutcome;
import com.urbanmove.telemetry.application.port.TelemetryEventWriter;
import com.urbanmove.telemetry.application.port.VehicleChange;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Escribe los vehículos que cambia un evento del bus y su marca PROCESSED en una sola transacción. */
public final class DynamoTelemetryEventWriter implements TelemetryEventWriter {
    private static final Duration PROCESSED_TTL = Duration.ofDays(7);

    private final DynamoDbClient dynamo;
    private final String table;
    private final Clock clock;

    public DynamoTelemetryEventWriter(DynamoDbClient dynamo, String table, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void apply(List<VehicleChange> changes, EventMetadata event) {
        List<TransactWriteItem> items = new ArrayList<>();
        for (VehicleChange change : changes) {
            items.add(change.expectedVersion() == null
                    ? put(table, TelemetryItems.toItem(change.vehicle(), 0), NOT_EXISTS, null)
                    : putVersioned(table, TelemetryItems.toItem(change.vehicle(), change.expectedVersion() + 1),
                            change.expectedVersion()));
        }
        items.add(put(table, processedItem(event, EventOutcome.APPLIED), NOT_EXISTS, null));
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, items.size() - 1)) {
                throw new DuplicateEventException(event.eventId());
            }
            for (int i = 0; i < changes.size(); i++) {
                if (failed(e, i)) {
                    throw new ConcurrentUpdateException(changes.get(i).vehicle().vehicleId());
                }
            }
            throw e;
        }
    }

    @Override
    public void markProcessed(EventMetadata event, EventOutcome outcome) {
        try {
            dynamo.putItem(r -> r.tableName(table).item(processedItem(event, outcome)).conditionExpression(NOT_EXISTS));
        } catch (ConditionalCheckFailedException alreadyMarked) {
            throw new DuplicateEventException(event.eventId());
        }
    }

    @Override
    public boolean registerIfAbsent(VehicleTelemetry vehicle) {
        try {
            dynamo.putItem(r -> r.tableName(table).item(TelemetryItems.toItem(vehicle, 0)).conditionExpression(NOT_EXISTS));
            return true;
        } catch (ConditionalCheckFailedException exists) {
            return false;
        }
    }

    private Map<String, AttributeValue> processedItem(EventMetadata event, EventOutcome outcome) {
        return Map.of(PK, s(TelemetryTable.processedKey(event.eventId().toString())),
                "eventType", s(event.eventType()),
                "outcome", s(outcome.name()),
                EXPIRES_AT, n(clock.instant().plus(PROCESSED_TTL).getEpochSecond()));
    }
}
