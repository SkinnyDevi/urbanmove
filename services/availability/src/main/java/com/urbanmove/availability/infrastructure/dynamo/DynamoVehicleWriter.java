package com.urbanmove.availability.infrastructure.dynamo;

import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.EXPIRES_AT;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.PK;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.NOT_EXISTS;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.failed;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.put;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.s;

import com.urbanmove.availability.application.ConcurrentUpdateException;
import com.urbanmove.availability.application.DuplicateEventException;
import com.urbanmove.availability.application.EventMetadata;
import com.urbanmove.availability.application.EventOutcome;
import com.urbanmove.availability.application.port.VehicleChange;
import com.urbanmove.availability.application.port.VehicleWriter;
import com.urbanmove.availability.domain.VehicleAvailability;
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

/** Adaptador DynamoDB del puerto de escritura: cambios de vehículos y PROCESSED#eventId en la misma transacción. */
public final class DynamoVehicleWriter implements VehicleWriter {
    private static final Duration PROCESSED_TTL = Duration.ofDays(7);

    private final DynamoDbClient dynamo;
    private final String table;
    private final Clock clock;

    public DynamoVehicleWriter(DynamoDbClient dynamo, String table, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void apply(List<VehicleChange> changes, EventMetadata event) {
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(put(table, processedItem(event, EventOutcome.APPLIED), NOT_EXISTS, null));
        for (VehicleChange change : changes) {
            VehicleAvailability.Snapshot vehicle = change.vehicle().snapshot();
            items.add(change.expectedVersion() == null
                    ? put(table, VehicleItems.toItem(vehicle, event.occurredAt(), 0), NOT_EXISTS, null)
                    : put(table, VehicleItems.toItem(vehicle, event.occurredAt(), change.expectedVersion() + 1),
                            "rowVersion = :expected", Map.of(":expected", n(change.expectedVersion()))));
        }
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, 0)) {
                throw new DuplicateEventException(event.eventId());
            }
            for (int i = 1; i < items.size(); i++) {
                if (failed(e, i)) {
                    throw new ConcurrentUpdateException("Vehicle " + changes.get(i - 1).vehicle().vehicleId()
                            + " changed while applying event " + event.eventId());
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
        }
    }

    @Override
    public boolean registerIfAbsent(VehicleAvailability vehicle) {
        VehicleAvailability.Snapshot snapshot = vehicle.snapshot();
        try {
            dynamo.putItem(r -> r.tableName(table).item(VehicleItems.toItem(snapshot, snapshot.updatedAt(), 0))
                    .conditionExpression(NOT_EXISTS));
            return true;
        } catch (ConditionalCheckFailedException exists) {
            return false;
        }
    }

    private Map<String, AttributeValue> processedItem(EventMetadata event, EventOutcome outcome) {
        long expiresAt = clock.instant().plus(PROCESSED_TTL).getEpochSecond();
        return Map.of(
                PK, s(AvailabilityTable.processedKey(event.eventId().toString())),
                "eventType", s(event.eventType()),
                "outcome", s(outcome.name()),
                "correlationId", s(event.correlationId()),
                "processedAt", s(clock.instant().toString()),
                EXPIRES_AT, n(expiresAt));
    }
}
