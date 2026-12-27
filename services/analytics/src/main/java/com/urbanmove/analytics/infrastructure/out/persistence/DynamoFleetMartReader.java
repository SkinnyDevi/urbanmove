package com.urbanmove.analytics.infrastructure.out.persistence;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;
import com.urbanmove.analytics.architecture.ports.out.persistence.FleetMartReader;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `FleetMartReader` sobre `urbanmove-analytics`. */
public final class DynamoFleetMartReader implements FleetMartReader {

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoFleetMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public FleetView findFleet(ZoneId zoneId, VehicleType vehicleType) {
        List<Map<String, AttributeValue>> rawItems =
                AnalyticsItems.queryByPk(dynamo, tableName, AnalyticsTable.FLEET_CURRENT_PK);
        Instant now = clock.instant();
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, now).orElse(now);
        Instant snapshotAt = latestSnapshotAt(rawItems, generatedAt);

        List<FleetStateBreakdown> items = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            FleetStateBreakdown breakdown = AnalyticsItems.fleetFromItem(item);
            if (zoneId != null && !zoneId.value().equals(breakdown.zoneRef().asNullableValue()))
                continue;
            if (vehicleType != null && !vehicleType.equals(breakdown.vehicleType()))
                continue;
            items.add(breakdown);
        }

        items.sort(Comparator
                .comparing((FleetStateBreakdown breakdown) -> breakdown.zoneRef().isPresent()
                        ? breakdown.zoneRef().asNullableValue()
                        : "")
                .thenComparing(breakdown -> breakdown.vehicleType().name()));

        return new FleetView(snapshotAt, generatedAt, items);
    }

    private static Instant latestSnapshotAt(List<Map<String, AttributeValue>> items, Instant fallback) {
        Instant latest = null;
        for (Map<String, AttributeValue> item : items) {
            var timestamp = AnalyticsItems.optionalString(item, "snapshotAt").map(Instant::parse);
            if (timestamp.isPresent() && (latest == null || timestamp.get().isAfter(latest)))
                latest = timestamp.get();
        }
        return latest != null ? latest : fallback;
    }
}
