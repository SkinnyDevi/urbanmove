package com.urbanmove.analytics.infrastructure.out.persistence;

import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_SK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.SK;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;
import com.urbanmove.analytics.architecture.model.demand.BalanceStatus;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.maintenance.CompletedByWork;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.WithdrawalsByReason;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/** Mapeo bidireccional entre los modelos de dominio de analytics y los ítems DynamoDB de `urbanmove-analytics`. */
public final class AnalyticsItems {

    public static final String SUMMARY_META_SK = "SUMMARY#META";
    public static final String LATEST_PERIOD_SK = "LATEST";
    public static final String USER_SK_PREFIX = "USER#";

    private AnalyticsItems() {
    }

    public static Map<String, AttributeValue> latestPeriodItem(PeriodType periodType, PeriodId period) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        return Map.of(
                PK, s(AnalyticsTable.latestPeriodPk(periodType)),
                SK, s(LATEST_PERIOD_SK),
                "periodType", s(periodType.name()),
                "period", s(period.value()));
    }

    public static Optional<PeriodId> resolveLatestPeriod(
            DynamoDbClient dynamo, String tableName, PeriodType periodType) {
        Objects.requireNonNull(dynamo, "dynamo");
        Objects.requireNonNull(tableName, "tableName");
        Objects.requireNonNull(periodType, "periodType");
        if (periodType == PeriodType.ALL) {
            return Optional.of(PeriodId.ALL);
        }
        Map<String, AttributeValue> item = dynamo.getItem(r -> r
                        .tableName(tableName)
                        .key(Map.of(
                                PK, s(AnalyticsTable.latestPeriodPk(periodType)),
                                SK, s(LATEST_PERIOD_SK))))
                .item();
        if (item == null || item.isEmpty() || !item.containsKey("period")) {
            return Optional.empty();
        }
        return Optional.of(new PeriodId(requireString(item, "period")));
    }

    public static List<Map<String, AttributeValue>> queryByPk(
            DynamoDbClient dynamo, String tableName, String pk) {
        Objects.requireNonNull(dynamo, "dynamo");
        Objects.requireNonNull(tableName, "tableName");
        Objects.requireNonNull(pk, "pk");
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryRequest.Builder request = QueryRequest.builder()
                    .tableName(tableName)
                    .keyConditionExpression("#pk = :pk")
                    .expressionAttributeNames(Map.of("#pk", PK))
                    .expressionAttributeValues(Map.of(":pk", s(pk)));
            if (startKey != null) {
                request.exclusiveStartKey(startKey);
            }
            QueryResponse response = dynamo.query(request.build());
            items.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
        return items;
    }

    // --- Summary ---

    public static Map<String, AttributeValue> toItem(AnalyticsSummary summary) {
        Objects.requireNonNull(summary, "summary");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.summaryPk(summary.periodType(), summary.period())));
        item.put(SK, s(SUMMARY_META_SK));
        item.put("periodType", s(summary.periodType().name()));
        item.put("period", s(summary.period().value()));
        item.put("generatedAt", s(summary.generatedAt().toString()));
        item.put("fleet", m(Map.of(
                "totalVehicles", n(summary.fleet().totalVehicles()),
                "available", n(summary.fleet().available()),
                "reserved", n(summary.fleet().reserved()),
                "inUse", n(summary.fleet().inUse()),
                "lowBattery", n(summary.fleet().lowBattery()),
                "withdrawn", n(summary.fleet().withdrawn()),
                "retired", n(summary.fleet().retired()))));
        item.put("users", m(Map.of(
                "registeredUsersCount", n(summary.users().registeredUsersCount()),
                "activeUsersCount", n(summary.users().activeUsersCount()))));
        item.put("reservations", m(Map.of(
                "createdCount", n(summary.reservations().createdCount()),
                "expiredCount", n(summary.reservations().expiredCount()),
                "cancelledCount", n(summary.reservations().cancelledCount()),
                "expirationRate", n(summary.reservations().expirationRate()),
                "unusedRate", n(summary.reservations().unusedRate()))));
        item.put("rides", m(Map.of(
                "totalRidesCount", n(summary.rides().totalRidesCount()),
                "avgDurationMinutes", n(summary.rides().avgDurationMinutes()),
                "avgCostEur", n(summary.rides().avgCostEur()),
                "totalRevenueEur", n(summary.rides().totalRevenueEur()))));
        item.put("maintenance", m(Map.of(
                "lowBatteryPendingCount", n(summary.maintenance().lowBatteryPendingCount()),
                "withdrawnPendingCount", n(summary.maintenance().withdrawnPendingCount()),
                "completedOrdersCount", n(summary.maintenance().completedOrdersCount()),
                "mttrHours", n(summary.maintenance().mttrHours()))));
        item.put("operations", m(Map.of(
                "ordersCreatedCount", n(summary.operations().ordersCreatedCount()),
                "ordersCompletedCount", n(summary.operations().ordersCompletedCount()),
                "ordersPendingCount", n(summary.operations().ordersPendingCount()),
                "avgDelaySeconds", n(summary.operations().avgDelaySeconds()))));
        item.put("demand", m(Map.of(
                "activeHotspotsCount", n(summary.demand().activeHotspotsCount()),
                "totalDemandSignals", n(summary.demand().totalDemandSignals()))));
        return item;
    }

    public static AnalyticsSummary summaryFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        Map<String, AttributeValue> fleet = requireMap(item, "fleet");
        Map<String, AttributeValue> users = requireMap(item, "users");
        Map<String, AttributeValue> reservations = requireMap(item, "reservations");
        Map<String, AttributeValue> rides = requireMap(item, "rides");
        Map<String, AttributeValue> maintenance = requireMap(item, "maintenance");
        Map<String, AttributeValue> operations = requireMap(item, "operations");
        Map<String, AttributeValue> demand = requireMap(item, "demand");

        return new AnalyticsSummary(
                PeriodType.fromValue(requireString(item, "periodType")),
                new PeriodId(requireString(item, "period")),
                Instant.parse(requireString(item, "generatedAt")),
                new AnalyticsSummary.FleetSummary(
                        requireInt(fleet, "totalVehicles"),
                        requireInt(fleet, "available"),
                        requireInt(fleet, "reserved"),
                        requireInt(fleet, "inUse"),
                        requireInt(fleet, "lowBattery"),
                        requireInt(fleet, "withdrawn"),
                        requireInt(fleet, "retired")),
                new AnalyticsSummary.UsersSummary(
                        requireInt(users, "registeredUsersCount"),
                        requireInt(users, "activeUsersCount")),
                new AnalyticsSummary.ReservationsSummary(
                        requireInt(reservations, "createdCount"),
                        requireInt(reservations, "expiredCount"),
                        requireInt(reservations, "cancelledCount"),
                        requireDouble(reservations, "expirationRate"),
                        requireDouble(reservations, "unusedRate")),
                new AnalyticsSummary.RidesSummary(
                        requireInt(rides, "totalRidesCount"),
                        requireDouble(rides, "avgDurationMinutes"),
                        requireDouble(rides, "avgCostEur"),
                        requireDouble(rides, "totalRevenueEur")),
                new AnalyticsSummary.MaintenanceSummary(
                        requireInt(maintenance, "lowBatteryPendingCount"),
                        requireInt(maintenance, "withdrawnPendingCount"),
                        requireInt(maintenance, "completedOrdersCount"),
                        requireDouble(maintenance, "mttrHours")),
                new AnalyticsSummary.OperationsSummary(
                        requireInt(operations, "ordersCreatedCount"),
                        requireInt(operations, "ordersCompletedCount"),
                        requireInt(operations, "ordersPendingCount"),
                        requireDouble(operations, "avgDelaySeconds")),
                new AnalyticsSummary.DemandSummary(
                        requireInt(demand, "activeHotspotsCount"),
                        requireInt(demand, "totalDemandSignals")));
    }

    // --- dm_demand ---

    public static Map<String, AttributeValue> toItem(DemandSlot slot, Instant generatedAt) {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(generatedAt, "generatedAt");
        DemandGrain grain = slot.vehicleType() == null ? DemandGrain.ZONE_HOUR : DemandGrain.ZONE_HOUR_TYPE;
        String typeSuffix = slot.vehicleType() == null ? "ALL" : "TYPE#" + slot.vehicleType().name();

        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.demandHourPk(slot.timeSlot().start())));
        item.put(SK, s("ZONE#" + slot.zoneId().value() + "#" + typeSuffix));
        item.put("grain", s(grain.name()));
        item.put("timeSlotStart", s(AnalyticsTable.formatUtcMillis(slot.timeSlot().start())));
        item.put("timeSlotEnd", s(AnalyticsTable.formatUtcMillis(slot.timeSlot().end())));
        item.put("zoneId", s(slot.zoneId().value()));
        if (slot.vehicleType() != null) {
            item.put("vehicleType", s(slot.vehicleType().name()));
        }
        item.put("availableAtEnd", n(slot.availableAtEnd()));
        item.put("demandSignals", n(slot.demandSignals()));
        item.put("reservationsCount", n(slot.reservationsCount()));
        item.put("directRidesCount", n(slot.directRidesCount()));
        item.put("hotspot", AttributeValue.fromBool(slot.hotspot()));
        item.put("balanceStatus", s(slot.balanceStatus().name()));
        if (slot.deficitAmount() != null) {
            item.put("deficitAmount", n(slot.deficitAmount()));
        }
        if (slot.surplusAmount() != null) {
            item.put("surplusAmount", n(slot.surplusAmount()));
        }
        if (slot.hotspot()) {
            int score = slot.deficitAmount() != null ? slot.deficitAmount() : 0;
            item.put(GSI1_PK, s(AnalyticsTable.demandHotspotsPk(slot.timeSlot().start())));
            item.put(GSI1_SK, s(String.format("%04d#%s#%s", score, slot.zoneId().value(), typeSuffix)));
        }
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static DemandSlot demandSlotFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        VehicleType vehicleType = optionalString(item, "vehicleType")
                .map(VehicleType::fromValue)
                .orElse(null);
        return new DemandSlot(
                new InstantRange(
                        Instant.parse(requireString(item, "timeSlotStart")),
                        Instant.parse(requireString(item, "timeSlotEnd"))),
                new ZoneId(requireString(item, "zoneId")),
                vehicleType,
                requireInt(item, "availableAtEnd"),
                requireInt(item, "demandSignals"),
                requireInt(item, "reservationsCount"),
                requireInt(item, "directRidesCount"),
                requireBoolean(item, "hotspot"),
                BalanceStatus.fromValue(requireString(item, "balanceStatus")),
                optionalInt(item, "deficitAmount").orElse(null),
                optionalInt(item, "surplusAmount").orElse(null));
    }

    public static DemandGrain demandGrainFromItem(Map<String, AttributeValue> item) {
        return optionalString(item, "grain")
                .map(raw -> switch (raw) {
                    case "ZONE_HOUR" -> DemandGrain.ZONE_HOUR;
                    default -> DemandGrain.ZONE_HOUR_TYPE;
                })
                .orElseGet(() -> item.containsKey("vehicleType")
                        ? DemandGrain.ZONE_HOUR_TYPE
                        : DemandGrain.ZONE_HOUR);
    }

    // --- dm_fleet ---

    public static Map<String, AttributeValue> toItem(
            FleetStateBreakdown breakdown, Instant snapshotAt, Instant generatedAt) {
        Objects.requireNonNull(breakdown, "breakdown");
        Objects.requireNonNull(snapshotAt, "snapshotAt");
        Objects.requireNonNull(generatedAt, "generatedAt");
        String zoneKey = breakdown.zoneRef().isPresent() ? breakdown.zoneRef().asNullableValue() : "NONE";

        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.FLEET_CURRENT_PK));
        item.put(SK, s("ZONE#" + zoneKey + "#TYPE#" + breakdown.vehicleType().name()));
        if (breakdown.zoneRef().isPresent()) {
            item.put("zoneId", s(breakdown.zoneRef().asNullableValue()));
        }
        item.put("vehicleType", s(breakdown.vehicleType().name()));
        item.put("availableCount", n(breakdown.availableCount()));
        item.put("reservedCount", n(breakdown.reservedCount()));
        item.put("inUseCount", n(breakdown.inUseCount()));
        item.put("lowBatteryCount", n(breakdown.lowBatteryCount()));
        item.put("withdrawnCount", n(breakdown.withdrawnCount()));
        item.put("chargingCount", n(breakdown.chargingCount()));
        item.put("repairingCount", n(breakdown.repairingCount()));
        item.put("readyForServiceCount", n(breakdown.readyForServiceCount()));
        item.put("retiredCount", n(breakdown.retiredCount()));
        item.put("totalCount", n(breakdown.totalCount()));
        item.put("activeFleetCount", n(breakdown.activeFleetCount()));
        item.put("snapshotAt", s(snapshotAt.toString()));
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static FleetStateBreakdown fleetFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        ZoneRef zoneRef = optionalString(item, "zoneId")
                .<ZoneRef>map(ZoneId::new)
                .orElse(ZoneRef.NONE);
        return new FleetStateBreakdown(
                zoneRef,
                VehicleType.fromValue(requireString(item, "vehicleType")),
                requireInt(item, "availableCount"),
                requireInt(item, "reservedCount"),
                requireInt(item, "inUseCount"),
                requireInt(item, "lowBatteryCount"),
                requireInt(item, "withdrawnCount"),
                requireInt(item, "chargingCount"),
                requireInt(item, "repairingCount"),
                requireInt(item, "readyForServiceCount"),
                requireInt(item, "retiredCount"),
                requireInt(item, "totalCount"),
                requireInt(item, "activeFleetCount"));
    }

    // --- dm_maintenance ---

    public static Map<String, AttributeValue> toItem(
            PeriodType periodType, PeriodId period, MaintenanceMetrics metrics, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.maintenancePk(periodType, period)));
        item.put(SK, s("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
        item.put("zoneId", s(metrics.zoneId().value()));
        item.put("vehicleType", s(metrics.vehicleType().name()));
        item.put("lowBatteryAlertsCount", n(metrics.lowBatteryAlertsCount()));
        item.put("lowBatteryPendingCount", n(metrics.lowBatteryPendingCount()));
        item.put("withdrawnPendingCount", n(metrics.withdrawnPendingCount()));
        item.put("withdrawalsByReason", m(Map.of(
                "LOW_BATTERY", n(metrics.withdrawalsByReason().lowBattery()),
                "BREAKDOWN", n(metrics.withdrawalsByReason().breakdown()),
                "EXCESS_USAGE", n(metrics.withdrawalsByReason().excessUsage()),
                "INSPECTION", n(metrics.withdrawalsByReason().inspection()),
                "VANDALISM", n(metrics.withdrawalsByReason().vandalism()))));
        item.put("completedOrdersCount", n(metrics.completedOrdersCount()));
        item.put("completedByWork", m(Map.of(
                "RECHARGE", n(metrics.completedByWork().recharge()),
                "REPAIR", n(metrics.completedByWork().repair()),
                "INSPECTION", n(metrics.completedByWork().inspection()))));
        item.put("totalOutOfServiceSeconds", n(metrics.totalOutOfServiceSeconds()));
        item.put("mttrSeconds", n(metrics.mttrSeconds()));
        item.put("mttrHours", n(metrics.mttrHours()));
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static MaintenanceMetrics maintenanceFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        Map<String, AttributeValue> reasons = requireMap(item, "withdrawalsByReason");
        Map<String, AttributeValue> work = requireMap(item, "completedByWork");
        return new MaintenanceMetrics(
                new ZoneId(requireString(item, "zoneId")),
                VehicleType.fromValue(requireString(item, "vehicleType")),
                requireInt(item, "lowBatteryAlertsCount"),
                requireInt(item, "lowBatteryPendingCount"),
                requireInt(item, "withdrawnPendingCount"),
                new WithdrawalsByReason(
                        requireInt(reasons, "LOW_BATTERY"),
                        requireInt(reasons, "BREAKDOWN"),
                        requireInt(reasons, "EXCESS_USAGE"),
                        requireInt(reasons, "INSPECTION"),
                        requireInt(reasons, "VANDALISM")),
                requireInt(item, "completedOrdersCount"),
                new CompletedByWork(
                        requireInt(work, "RECHARGE"),
                        requireInt(work, "REPAIR"),
                        requireInt(work, "INSPECTION")),
                requireLong(item, "totalOutOfServiceSeconds"),
                requireDouble(item, "mttrSeconds"),
                requireDouble(item, "mttrHours"));
    }

    // --- dm_operations ---

    public static Map<String, AttributeValue> toItem(
            PeriodType periodType, PeriodId period, OperationsMetrics metrics, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.operationsPk(periodType, period)));
        item.put(SK, s("ROUTE#" + metrics.sourceZoneId().value()
                + "#" + metrics.targetZoneId().value()
                + "#TYPE#" + metrics.vehicleType().name()
                + "#" + metrics.strategy().name()));
        item.put("sourceZoneId", s(metrics.sourceZoneId().value()));
        item.put("targetZoneId", s(metrics.targetZoneId().value()));
        item.put("vehicleType", s(metrics.vehicleType().name()));
        item.put("strategy", s(metrics.strategy().name()));
        item.put("ordersCreatedCount", n(metrics.ordersCreatedCount()));
        item.put("ordersCompletedCount", n(metrics.ordersCompletedCount()));
        item.put("ordersPendingCount", n(metrics.ordersPendingCount()));
        item.put("completionRate", n(metrics.completionRate()));
        item.put("plannedVehiclesCount", n(metrics.plannedVehiclesCount()));
        item.put("movedVehiclesCount", n(metrics.movedVehiclesCount()));
        item.put("totalExecutionSeconds", n(metrics.totalExecutionSeconds()));
        item.put("avgExecutionSeconds", n(metrics.avgExecutionSeconds()));
        item.put("totalDelaySeconds", n(metrics.totalDelaySeconds()));
        item.put("avgDelaySeconds", n(metrics.avgDelaySeconds()));
        item.put("onTimeOrdersCount", n(metrics.onTimeOrdersCount()));
        item.put("onTimeRate", n(metrics.onTimeRate()));
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static OperationsMetrics operationsFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        return new OperationsMetrics(
                new ZoneId(requireString(item, "sourceZoneId")),
                new ZoneId(requireString(item, "targetZoneId")),
                VehicleType.fromValue(requireString(item, "vehicleType")),
                RelocationStrategy.fromValue(requireString(item, "strategy")),
                requireInt(item, "ordersCreatedCount"),
                requireInt(item, "ordersCompletedCount"),
                requireInt(item, "ordersPendingCount"),
                requireDouble(item, "completionRate"),
                requireInt(item, "plannedVehiclesCount"),
                requireInt(item, "movedVehiclesCount"),
                requireLong(item, "totalExecutionSeconds"),
                requireDouble(item, "avgExecutionSeconds"),
                requireLong(item, "totalDelaySeconds"),
                requireDouble(item, "avgDelaySeconds"),
                requireInt(item, "onTimeOrdersCount"),
                requireDouble(item, "onTimeRate"));
    }

    // --- dm_rides ---

    public static Map<String, AttributeValue> toItem(
            PeriodType periodType, PeriodId period, RideMetrics metrics, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.ridesPk(periodType, period)));
        item.put(SK, s("OD#" + metrics.originZoneId().value()
                + "#" + metrics.destinationZoneId().value()
                + "#SLOT#" + metrics.timeSlotLabel().value()
                + "#TYPE#" + metrics.vehicleType().name()));
        item.put("originZoneId", s(metrics.originZoneId().value()));
        item.put("destinationZoneId", s(metrics.destinationZoneId().value()));
        item.put("vehicleType", s(metrics.vehicleType().name()));
        item.put("timeSlotLabel", s(metrics.timeSlotLabel().value()));
        item.put("ridesCount", n(metrics.ridesCount()));
        item.put("totalDurationSeconds", n(metrics.totalDurationSeconds()));
        item.put("avgDurationSeconds", n(metrics.avgDurationSeconds()));
        item.put("avgDurationMinutes", n(metrics.avgDurationMinutes()));
        if (metrics.totalDistanceKm() != null) {
            item.put("totalDistanceKm", n(metrics.totalDistanceKm()));
        }
        if (metrics.avgDistanceKm() != null) {
            item.put("avgDistanceKm", n(metrics.avgDistanceKm()));
        }
        item.put("totalRevenueEur", n(metrics.totalRevenueEur()));
        item.put("avgCostEur", n(metrics.avgCostEur()));
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static RideMetrics ridesFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        return new RideMetrics(
                new ZoneId(requireString(item, "originZoneId")),
                new ZoneId(requireString(item, "destinationZoneId")),
                VehicleType.fromValue(requireString(item, "vehicleType")),
                new TimeSlotLabel(requireString(item, "timeSlotLabel")),
                requireInt(item, "ridesCount"),
                requireLong(item, "totalDurationSeconds"),
                requireDouble(item, "avgDurationSeconds"),
                requireDouble(item, "avgDurationMinutes"),
                optionalDouble(item, "totalDistanceKm").orElse(null),
                optionalDouble(item, "avgDistanceKm").orElse(null),
                requireDouble(item, "totalRevenueEur"),
                requireDouble(item, "avgCostEur"));
    }

    // --- dm_reservations ---

    public static Map<String, AttributeValue> toItem(
            PeriodType periodType, PeriodId period, ReservationMetrics metrics, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.reservationsPk(periodType, period)));
        item.put(SK, s("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
        item.put("zoneId", s(metrics.zoneId().value()));
        item.put("vehicleType", s(metrics.vehicleType().name()));
        item.put("createdCount", n(metrics.createdCount()));
        item.put("convertedCount", n(metrics.convertedCount()));
        item.put("cancelledCount", n(metrics.cancelledCount()));
        item.put("expiredCount", n(metrics.expiredCount()));
        item.put("unusedCount", n(metrics.unusedCount()));
        item.put("expirationRate", n(metrics.expirationRate()));
        item.put("cancellationRate", n(metrics.cancellationRate()));
        item.put("unusedRate", n(metrics.unusedRate()));
        item.put("conversionRate", n(metrics.conversionRate()));
        if (metrics.avgReservationLeadSeconds() != null) {
            item.put("avgReservationLeadSeconds", n(metrics.avgReservationLeadSeconds()));
        }
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static ReservationMetrics reservationsFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        return new ReservationMetrics(
                new ZoneId(requireString(item, "zoneId")),
                VehicleType.fromValue(requireString(item, "vehicleType")),
                requireInt(item, "createdCount"),
                requireInt(item, "convertedCount"),
                requireInt(item, "cancelledCount"),
                requireInt(item, "expiredCount"),
                requireInt(item, "unusedCount"),
                requireDouble(item, "expirationRate"),
                requireDouble(item, "cancellationRate"),
                requireDouble(item, "unusedRate"),
                requireDouble(item, "conversionRate"),
                optionalDouble(item, "avgReservationLeadSeconds").orElse(null));
    }

    // --- dm_users ---

    public static Map<String, AttributeValue> toSummaryItem(
            PeriodType periodType, PeriodId period, UsersSummary summary, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.usersPk(periodType, period)));
        item.put(SK, s(SUMMARY_META_SK));
        item.put("registeredUsersCount", n(summary.registeredUsersCount()));
        item.put("activeUsersCount", n(summary.activeUsersCount()));
        item.put("totalRidesCount", n(summary.totalRidesCount()));
        item.put("totalCancellationsCount", n(summary.totalCancellationsCount()));
        item.put("totalExpirationsCount", n(summary.totalExpirationsCount()));
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static UsersSummary usersSummaryFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        return new UsersSummary(
                requireInt(item, "registeredUsersCount"),
                requireInt(item, "activeUsersCount"),
                requireInt(item, "totalRidesCount"),
                requireInt(item, "totalCancellationsCount"),
                requireInt(item, "totalExpirationsCount"));
    }

    public static Map<String, AttributeValue> toItem(
            PeriodType periodType, PeriodId period, UserMetrics metrics, Instant generatedAt) {
        Objects.requireNonNull(periodType, "periodType");
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(metrics, "metrics");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AnalyticsTable.usersPk(periodType, period)));
        item.put(SK, s(USER_SK_PREFIX + metrics.userId().value()));
        item.put("userId", s(metrics.userId().value()));
        item.put("role", s(metrics.role().value()));
        item.put("reservationsCount", n(metrics.reservationsCount()));
        item.put("cancellationsCount", n(metrics.cancellationsCount()));
        item.put("expirationsCount", n(metrics.expirationsCount()));
        item.put("ridesCount", n(metrics.ridesCount()));
        item.put("totalDurationSeconds", n(metrics.totalDurationSeconds()));
        item.put("totalDistanceKm", n(metrics.totalDistanceKm()));
        item.put("totalSpendEur", n(metrics.totalSpendEur()));
        item.put("isActive", AttributeValue.fromBool(metrics.isActive()));
        if (metrics.lastActivityAt() != null) {
            item.put("lastActivityAt", s(metrics.lastActivityAt().toString()));
        }
        item.put("generatedAt", s(generatedAt.toString()));
        return item;
    }

    public static UserMetrics userFromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        return new UserMetrics(
                new UserId(requireString(item, "userId")),
                Role.fromValue(requireString(item, "role")),
                requireInt(item, "reservationsCount"),
                requireInt(item, "cancellationsCount"),
                requireInt(item, "expirationsCount"),
                requireInt(item, "ridesCount"),
                requireLong(item, "totalDurationSeconds"),
                requireDouble(item, "totalDistanceKm"),
                requireDouble(item, "totalSpendEur"),
                requireBoolean(item, "isActive"),
                optionalString(item, "lastActivityAt").map(Instant::parse).orElse(null));
    }

    public static Optional<Instant> latestGeneratedAt(
            List<Map<String, AttributeValue>> items, Instant fallback) {
        Instant latest = null;
        for (Map<String, AttributeValue> item : items) {
            Optional<Instant> ts = optionalString(item, "generatedAt").map(Instant::parse);
            if (ts.isPresent() && (latest == null || ts.get().isAfter(latest))) {
                latest = ts.get();
            }
        }
        return Optional.ofNullable(latest != null ? latest : fallback);
    }

    public static Optional<String> optionalString(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.s() == null) {
            return Optional.empty();
        }
        return Optional.of(attr.s());
    }

    public static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    public static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    public static AttributeValue n(double value) {
        return AttributeValue.fromN(Double.toString(value));
    }

    private static AttributeValue m(Map<String, AttributeValue> map) {
        return AttributeValue.fromM(map);
    }

    private static String requireString(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.s() == null) {
            throw new IllegalStateException("Missing string attribute: " + name);
        }
        return attr.s();
    }

    private static int requireInt(Map<String, AttributeValue> item, String name) {
        return Integer.parseInt(requireNumber(item, name));
    }

    private static long requireLong(Map<String, AttributeValue> item, String name) {
        return Long.parseLong(requireNumber(item, name));
    }

    private static double requireDouble(Map<String, AttributeValue> item, String name) {
        return Double.parseDouble(requireNumber(item, name));
    }

    private static Optional<Integer> optionalInt(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.n() == null) {
            return Optional.empty();
        }
        return Optional.of(Integer.parseInt(attr.n()));
    }

    private static Optional<Double> optionalDouble(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.n() == null) {
            return Optional.empty();
        }
        return Optional.of(Double.parseDouble(attr.n()));
    }

    private static boolean requireBoolean(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.bool() == null) {
            throw new IllegalStateException("Missing boolean attribute: " + name);
        }
        return attr.bool();
    }

    private static Map<String, AttributeValue> requireMap(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || !attr.hasM()) {
            throw new IllegalStateException("Missing map attribute: " + name);
        }
        return attr.m();
    }

    private static String requireNumber(Map<String, AttributeValue> item, String name) {
        AttributeValue attr = item.get(name);
        if (attr == null || attr.n() == null) {
            throw new IllegalStateException("Missing number attribute: " + name);
        }
        return attr.n();
    }
}
