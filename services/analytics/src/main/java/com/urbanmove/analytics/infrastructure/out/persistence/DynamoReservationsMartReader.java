package com.urbanmove.analytics.infrastructure.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;
import com.urbanmove.analytics.architecture.ports.out.persistence.ReservationsMartReader;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `ReservationsMartReader` sobre `urbanmove-analytics`. */
public final class DynamoReservationsMartReader implements ReservationsMartReader {

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoReservationsMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public ReservationsView findReservations(
            PeriodType periodType, PeriodId period, ZoneId zoneId, VehicleType vehicleType) {
        PeriodId targetPeriod = period != null
                ? period
                : AnalyticsItems.resolveLatestPeriod(dynamo, tableName, periodType).orElse(PeriodId.ALL);
        List<Map<String, AttributeValue>> rawItems = AnalyticsItems.queryByPk(
                dynamo, tableName, AnalyticsTable.reservationsPk(periodType, targetPeriod));
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, clock.instant()).orElse(clock.instant());

        List<ReservationMetrics> items = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            ReservationMetrics metrics = AnalyticsItems.reservationsFromItem(item);
            if (zoneId != null && !zoneId.equals(metrics.zoneId())) {
                continue;
            }
            if (vehicleType != null && !vehicleType.equals(metrics.vehicleType())) {
                continue;
            }
            items.add(metrics);
        }

        items.sort(Comparator
                .comparing((ReservationMetrics m) -> m.zoneId().value())
                .thenComparing(m -> m.vehicleType().name()));

        return new ReservationsView(periodType, targetPeriod, generatedAt, items);
    }
}
