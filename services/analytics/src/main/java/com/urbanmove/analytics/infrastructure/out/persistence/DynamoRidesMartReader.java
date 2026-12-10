package com.urbanmove.analytics.infrastructure.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.rides.RidesView;
import com.urbanmove.analytics.architecture.ports.out.persistence.RidesMartReader;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `RidesMartReader` sobre `urbanmove-analytics`. */
public final class DynamoRidesMartReader implements RidesMartReader {

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoRidesMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public RidesView findRides(
            PeriodType periodType,
            PeriodId period,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            VehicleType vehicleType,
            TimeSlotLabel timeSlot) {
        PeriodId targetPeriod = period != null
                ? period
                : AnalyticsItems.resolveLatestPeriod(dynamo, tableName, periodType).orElse(PeriodId.ALL);
        List<Map<String, AttributeValue>> rawItems = AnalyticsItems.queryByPk(
                dynamo, tableName, AnalyticsTable.ridesPk(periodType, targetPeriod));
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, clock.instant()).orElse(clock.instant());

        List<RideMetrics> items = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            RideMetrics metrics = AnalyticsItems.ridesFromItem(item);
            if (originZoneId != null && !originZoneId.equals(metrics.originZoneId())) {
                continue;
            }
            if (destinationZoneId != null && !destinationZoneId.equals(metrics.destinationZoneId())) {
                continue;
            }
            if (vehicleType != null && !vehicleType.equals(metrics.vehicleType())) {
                continue;
            }
            if (timeSlot != null && !timeSlot.equals(metrics.timeSlotLabel())) {
                continue;
            }
            items.add(metrics);
        }

        items.sort(Comparator
                .comparingInt(RideMetrics::ridesCount).reversed()
                .thenComparing(m -> m.originZoneId().value())
                .thenComparing(m -> m.destinationZoneId().value())
                .thenComparing(m -> m.timeSlotLabel().value())
                .thenComparing(m -> m.vehicleType().name()));

        return new RidesView(periodType, targetPeriod, generatedAt, items);
    }
}
