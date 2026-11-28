package com.urbanmove.telemetry.infrastructure.dynamo;

import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.failed;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.put;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.putVersioned;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_PK;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_SK;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.PK;

import com.urbanmove.telemetry.application.ConcurrentUpdateException;
import com.urbanmove.telemetry.application.port.OutgoingEvent;
import com.urbanmove.telemetry.application.port.ReadingWriter;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import com.urbanmove.telemetry.infrastructure.events.EventEnvelopes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Guarda una lectura con bloqueo optimista; si hay alerta, la deja en la bandeja de salida en la misma transacción. */
public final class DynamoReadingWriter implements ReadingWriter {
    private final DynamoDbClient dynamo;
    private final String table;
    private final EventEnvelopes envelopes;

    public DynamoReadingWriter(DynamoDbClient dynamo, String table, EventEnvelopes envelopes) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.envelopes = Objects.requireNonNull(envelopes);
    }

    @Override
    public void save(VehicleTelemetry vehicle, long expectedVersion, List<OutgoingEvent> events) {
        TransactWriteItem change = putVersioned(table, TelemetryItems.toItem(vehicle, expectedVersion + 1), expectedVersion);
        if (events.isEmpty()) {
            saveAlone(change, vehicle);
            return;
        }
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(change);
        events.forEach(event -> items.add(put(table, outboxItem(event), null, null)));
        try {
            dynamo.transactWriteItems(r -> r.transactItems(items));
        } catch (TransactionCanceledException e) {
            if (failed(e, 0)) {
                throw new ConcurrentUpdateException(vehicle.vehicleId());
            }
            throw e;
        }
    }

    private void saveAlone(TransactWriteItem change, VehicleTelemetry vehicle) {
        try {
            dynamo.putItem(r -> r.tableName(table).item(change.put().item())
                    .conditionExpression(change.put().conditionExpression())
                    .expressionAttributeValues(change.put().expressionAttributeValues()));
        } catch (ConditionalCheckFailedException e) {
            throw new ConcurrentUpdateException(vehicle.vehicleId());
        }
    }

    private Map<String, AttributeValue> outboxItem(OutgoingEvent event) {
        return Map.of(PK, s(TelemetryTable.outboxKey(event.eventId().toString())),
                GSI1_PK, s(TelemetryTable.OUTBOX_PARTITION),
                GSI1_SK, s(EventEnvelopes.timestamp(event.event().occurredAt()) + "#" + event.eventId()),
                "eventId", s(event.eventId().toString()),
                "eventType", s(event.event().eventType()),
                "envelope", s(envelopes.toJson(event)));
    }
}
