package com.urbanmove.telemetry.infrastructure.dynamo;

import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.PK;

import com.urbanmove.telemetry.application.port.ProcessedEvents;
import com.urbanmove.telemetry.application.port.TelemetryReader;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Lecturas consistentes por clave: telemetría de un vehículo y eventos procesados. */
public final class DynamoTelemetryReader implements TelemetryReader, ProcessedEvents {
    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoTelemetryReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public Optional<VehicleTelemetry> findById(VehicleId id) {
        return get(TelemetryTable.vehicleKey(id.value())).map(TelemetryItems::toTelemetry);
    }

    @Override
    public boolean isProcessed(UUID eventId) {
        return get(TelemetryTable.processedKey(eventId.toString())).isPresent();
    }

    private Optional<Map<String, AttributeValue>> get(String key) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(Map.of(PK, s(key)))).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(item);
    }
}
