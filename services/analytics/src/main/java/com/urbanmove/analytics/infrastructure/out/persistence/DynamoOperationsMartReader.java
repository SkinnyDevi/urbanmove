package com.urbanmove.analytics.infrastructure.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;
import com.urbanmove.analytics.architecture.ports.out.persistence.OperationsMartReader;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `OperationsMartReader` sobre `urbanmove-analytics`. */
public final class DynamoOperationsMartReader implements OperationsMartReader {

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoOperationsMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public OperationsView findOperations(
            PeriodType periodType,
            PeriodId period,
            ZoneId sourceZoneId,
            ZoneId targetZoneId,
            VehicleType vehicleType,
            RelocationStrategy strategy) {
        PeriodId targetPeriod = period != null
                ? period
                : AnalyticsItems.resolveLatestPeriod(dynamo, tableName, periodType).orElse(PeriodId.ALL);
        List<Map<String, AttributeValue>> rawItems = AnalyticsItems.queryByPk(
                dynamo, tableName, AnalyticsTable.operationsPk(periodType, targetPeriod));
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, clock.instant()).orElse(clock.instant());

        List<OperationsMetrics> items = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            OperationsMetrics metrics = AnalyticsItems.operationsFromItem(item);
            if (sourceZoneId != null && !sourceZoneId.equals(metrics.sourceZoneId())) {
                continue;
            }
            if (targetZoneId != null && !targetZoneId.equals(metrics.targetZoneId())) {
                continue;
            }
            if (vehicleType != null && !vehicleType.equals(metrics.vehicleType())) {
                continue;
            }
            if (strategy != null && !strategy.equals(metrics.strategy())) {
                continue;
            }
            items.add(metrics);
        }

        items.sort(Comparator
                .comparing((OperationsMetrics m) -> m.sourceZoneId().value())
                .thenComparing(m -> m.targetZoneId().value())
                .thenComparing(m -> m.vehicleType().name())
                .thenComparing(m -> m.strategy().name()));

        return new OperationsView(periodType, targetPeriod, generatedAt, items);
    }
}
