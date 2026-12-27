package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Adaptador DynamoDB para proyectar los 7 Data Marts y el resumen ejecutivo en urbanmove-analytics. */
public final class DynamoAnalyticsMartStore implements AnalyticsMartStore {

    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDb;
    private final String tableName;

    public DynamoAnalyticsMartStore(DynamoDbClient dynamoDb, String tableName) {
        this.dynamoDb = Objects.requireNonNull(dynamoDb, "dynamoDb");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public void saveDemand(DemandMart mart) {
        Objects.requireNonNull(mart, "mart");
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (DemandMart.DemandSlot slot : mart.items())
            putItem(toDemandItem(mart, slot, generatedAt));
    }

    private static Map<String, AttributeValue> toDemandItem(
            DemandMart mart,
            DemandMart.DemandSlot slot,
            String generatedAt) {
        String hourStart = UTC_ISO_MILLIS.format(slot.start());
        String hourEnd = UTC_ISO_MILLIS.format(slot.end());
        String sk = slot.vehicleType() != null
                ? "ZONE#" + slot.zoneId().value() + "#TYPE#" + slot.vehicleType().name()
                : "ZONE#" + slot.zoneId().value() + "#ALL";

        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(AnalyticsTable.DM_DEMAND_PREFIX + "HOUR#" + hourStart));
        item.put(AnalyticsTable.SK, str(sk));
        item.put("grain", str(mart.grain().name()));
        item.put("timeSlotStart", str(hourStart));
        item.put("timeSlotEnd", str(hourEnd));
        item.put("zoneId", str(slot.zoneId().value()));
        if (slot.vehicleType() != null)
            item.put("vehicleType", str(slot.vehicleType().name()));
        item.put("availableAtEnd", num(slot.availableAtEnd()));
        item.put("demandSignals", num(slot.demandSignals()));
        item.put("reservationsCount", num(slot.reservationsCount()));
        item.put("directRidesCount", num(slot.directRidesCount()));
        item.put("hotspot", bool(slot.hotspot()));
        item.put("balanceStatus", str(slot.balanceStatus().name()));
        if (slot.deficitAmount() != null)
            item.put("deficitAmount", num(slot.deficitAmount()));
        if (slot.surplusAmount() != null)
            item.put("surplusAmount", num(slot.surplusAmount()));
        item.put("hotspotMaxAvailable", num(mart.thresholds().hotspotMaxAvailable()));
        item.put("hotspotMinSignals", num(mart.thresholds().hotspotMinSignals()));
        item.put("surplusMinAvailable", num(mart.thresholds().surplusMinAvailable()));
        item.put("generatedAt", str(generatedAt));

        if (slot.hotspot()) {
            int deficit = slot.deficitAmount() != null ? slot.deficitAmount() : 0;
            String gsi1Sk = String.format("%04d#%s", deficit, slot.zoneId().value())
                    + (slot.vehicleType() != null ? "#" + slot.vehicleType().name() : "");
            item.put(AnalyticsTable.GSI1_PK, str(AnalyticsTable.DM_DEMAND_HOTSPOTS_PREFIX + hourStart));
            item.put(AnalyticsTable.GSI1_SK, str(gsi1Sk));
        }
        return item;
    }

    @Override
    public void saveFleet(FleetMart mart) {
        Objects.requireNonNull(mart, "mart");
        String snapshotAt = UTC_ISO_MILLIS.format(mart.snapshotAt());
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (FleetMart.FleetStateBreakdown breakdown : mart.items())
            putItem(toFleetItem(breakdown, snapshotAt, generatedAt));
    }

    private static Map<String, AttributeValue> toFleetItem(
            FleetMart.FleetStateBreakdown breakdown,
            String snapshotAt,
            String generatedAt) {
        String zoneSegment = breakdown.zoneId().isPresent() ? breakdown.zoneId().asNullableValue() : "NONE";
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(AnalyticsTable.DM_FLEET_CURRENT));
        item.put(AnalyticsTable.SK, str("ZONE#" + zoneSegment + "#TYPE#" + breakdown.vehicleType().name()));
        if (breakdown.zoneId().isPresent())
            item.put("zoneId", str(breakdown.zoneId().asNullableValue()));
        item.put("vehicleType", str(breakdown.vehicleType().name()));
        item.put("availableCount", num(breakdown.availableCount()));
        item.put("reservedCount", num(breakdown.reservedCount()));
        item.put("inUseCount", num(breakdown.inUseCount()));
        item.put("lowBatteryCount", num(breakdown.lowBatteryCount()));
        item.put("withdrawnCount", num(breakdown.withdrawnCount()));
        item.put("chargingCount", num(breakdown.chargingCount()));
        item.put("repairingCount", num(breakdown.repairingCount()));
        item.put("readyForServiceCount", num(breakdown.readyForServiceCount()));
        item.put("retiredCount", num(breakdown.retiredCount()));
        item.put("totalCount", num(breakdown.totalCount()));
        item.put("activeFleetCount", num(breakdown.activeFleetCount()));
        item.put("snapshotAt", str(snapshotAt));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveMaintenance(MaintenanceMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_MAINTENANCE_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (MaintenanceMart.MaintenanceMetrics metrics : mart.items())
            putItem(toMaintenanceItem(pk, mart.periodKey(), metrics, generatedAt));
    }

    private static Map<String, AttributeValue> toMaintenanceItem(
            String pk,
            PeriodKey periodKey,
            MaintenanceMart.MaintenanceMetrics metrics,
            String generatedAt) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
        item.put("periodType", str(periodKey.periodType().name()));
        item.put("period", str(periodKey.period()));
        item.put("zoneId", str(metrics.zoneId().value()));
        item.put("vehicleType", str(metrics.vehicleType().name()));
        item.put("lowBatteryAlertsCount", num(metrics.lowBatteryAlertsCount()));
        item.put("lowBatteryPendingCount", num(metrics.lowBatteryPendingCount()));
        item.put("withdrawnPendingCount", num(metrics.withdrawnPendingCount()));
        item.put("withdrawalsByReason", AttributeValue.fromM(Map.of(
                "LOW_BATTERY", num(metrics.withdrawalsByReason().lowBattery()),
                "BREAKDOWN", num(metrics.withdrawalsByReason().breakdown()),
                "EXCESS_USAGE", num(metrics.withdrawalsByReason().excessUsage()),
                "INSPECTION", num(metrics.withdrawalsByReason().inspection()),
                "VANDALISM", num(metrics.withdrawalsByReason().vandalism()))));
        item.put("completedOrdersCount", num(metrics.completedOrdersCount()));
        item.put("completedByWork", AttributeValue.fromM(Map.of(
                "RECHARGE", num(metrics.completedByWork().recharge()),
                "REPAIR", num(metrics.completedByWork().repair()),
                "INSPECTION", num(metrics.completedByWork().inspection()))));
        item.put("totalOutOfServiceSeconds", num(metrics.totalOutOfServiceSeconds()));
        item.put("mttrSeconds", num(metrics.mttrSeconds()));
        item.put("mttrHours", num(metrics.mttrHours()));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveOperations(OperationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_OPERATIONS_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (OperationsMart.OperationsMetrics metrics : mart.items())
            putItem(toOperationsItem(pk, mart.periodKey(), metrics, generatedAt));
    }

    private static Map<String, AttributeValue> toOperationsItem(
            String pk,
            PeriodKey periodKey,
            OperationsMart.OperationsMetrics metrics,
            String generatedAt) {
        String sk = "ROUTE#" + metrics.sourceZoneId().value() + "#" + metrics.targetZoneId().value()
                + "#TYPE#" + metrics.vehicleType().name() + "#" + metrics.strategy().name();
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str(sk));
        item.put("periodType", str(periodKey.periodType().name()));
        item.put("period", str(periodKey.period()));
        item.put("sourceZoneId", str(metrics.sourceZoneId().value()));
        item.put("targetZoneId", str(metrics.targetZoneId().value()));
        item.put("vehicleType", str(metrics.vehicleType().name()));
        item.put("strategy", str(metrics.strategy().name()));
        item.put("ordersCreatedCount", num(metrics.ordersCreatedCount()));
        item.put("ordersCompletedCount", num(metrics.ordersCompletedCount()));
        item.put("ordersPendingCount", num(metrics.ordersPendingCount()));
        item.put("completionRate", num(metrics.completionRate()));
        item.put("plannedVehiclesCount", num(metrics.plannedVehiclesCount()));
        item.put("movedVehiclesCount", num(metrics.movedVehiclesCount()));
        item.put("totalExecutionSeconds", num(metrics.totalExecutionSeconds()));
        item.put("avgExecutionSeconds", num(metrics.avgExecutionSeconds()));
        item.put("totalDelaySeconds", num(metrics.totalDelaySeconds()));
        item.put("avgDelaySeconds", num(metrics.avgDelaySeconds()));
        item.put("onTimeOrdersCount", num(metrics.onTimeOrdersCount()));
        item.put("onTimeRate", num(metrics.onTimeRate()));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveRides(RidesMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_RIDES_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (RidesMart.RideMetrics metrics : mart.items())
            putItem(toRideItem(pk, mart.periodKey(), metrics, generatedAt));
    }

    private static Map<String, AttributeValue> toRideItem(
            String pk,
            PeriodKey periodKey,
            RidesMart.RideMetrics metrics,
            String generatedAt) {
        String sk = "OD#" + metrics.originZoneId().value() + "#" + metrics.destinationZoneId().value()
                + "#SLOT#" + metrics.timeSlotLabel() + "#TYPE#" + metrics.vehicleType().name();
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str(sk));
        item.put("periodType", str(periodKey.periodType().name()));
        item.put("period", str(periodKey.period()));
        item.put("originZoneId", str(metrics.originZoneId().value()));
        item.put("destinationZoneId", str(metrics.destinationZoneId().value()));
        item.put("vehicleType", str(metrics.vehicleType().name()));
        item.put("timeSlotLabel", str(metrics.timeSlotLabel()));
        item.put("ridesCount", num(metrics.ridesCount()));
        item.put("totalDurationSeconds", num(metrics.totalDurationSeconds()));
        item.put("avgDurationSeconds", num(metrics.avgDurationSeconds()));
        item.put("avgDurationMinutes", num(metrics.avgDurationMinutes()));
        if (metrics.totalDistanceKm() != null)
            item.put("totalDistanceKm", num(metrics.totalDistanceKm()));
        if (metrics.avgDistanceKm() != null)
            item.put("avgDistanceKm", num(metrics.avgDistanceKm()));
        item.put("totalRevenueEur", num(metrics.totalRevenueEur()));
        item.put("avgCostEur", num(metrics.avgCostEur()));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveReservations(ReservationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_RESERVATIONS_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (ReservationsMart.ReservationMetrics metrics : mart.items())
            putItem(toReservationItem(pk, mart.periodKey(), metrics, generatedAt));
    }

    private static Map<String, AttributeValue> toReservationItem(
            String pk,
            PeriodKey periodKey,
            ReservationsMart.ReservationMetrics metrics,
            String generatedAt) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
        item.put("periodType", str(periodKey.periodType().name()));
        item.put("period", str(periodKey.period()));
        item.put("zoneId", str(metrics.zoneId().value()));
        item.put("vehicleType", str(metrics.vehicleType().name()));
        item.put("createdCount", num(metrics.createdCount()));
        item.put("convertedCount", num(metrics.convertedCount()));
        item.put("cancelledCount", num(metrics.cancelledCount()));
        item.put("expiredCount", num(metrics.expiredCount()));
        item.put("unusedCount", num(metrics.unusedCount()));
        item.put("expirationRate", num(metrics.expirationRate()));
        item.put("cancellationRate", num(metrics.cancellationRate()));
        item.put("unusedRate", num(metrics.unusedRate()));
        item.put("conversionRate", num(metrics.conversionRate()));
        if (metrics.avgReservationLeadSeconds() != null)
            item.put("avgReservationLeadSeconds", num(metrics.avgReservationLeadSeconds()));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveUsers(UsersMart mart) {
        Objects.requireNonNull(mart, "mart");
        String periodSuffix = mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String pk = AnalyticsTable.DM_USERS_PREFIX + periodSuffix;
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());

        putItem(toUsersSummaryItem(pk, mart, generatedAt));

        String rankingPk = AnalyticsTable.DM_USERS_RANKING_PREFIX + periodSuffix;
        for (UsersMart.UserMetrics metrics : mart.items())
            putItem(toUserMetricsItem(pk, rankingPk, mart.periodKey(), metrics, generatedAt));
    }

    private static Map<String, AttributeValue> toUsersSummaryItem(
            String pk,
            UsersMart mart,
            String generatedAt) {
        Map<String, AttributeValue> summaryItem = new LinkedHashMap<>();
        summaryItem.put(AnalyticsTable.PK, str(pk));
        summaryItem.put(AnalyticsTable.SK, str("SUMMARY#META"));
        summaryItem.put("periodType", str(mart.periodKey().periodType().name()));
        summaryItem.put("period", str(mart.periodKey().period()));
        summaryItem.put("registeredUsersCount", num(mart.summary().registeredUsersCount()));
        summaryItem.put("activeUsersCount", num(mart.summary().activeUsersCount()));
        summaryItem.put("totalRidesCount", num(mart.summary().totalRidesCount()));
        summaryItem.put("totalCancellationsCount", num(mart.summary().totalCancellationsCount()));
        summaryItem.put("totalExpirationsCount", num(mart.summary().totalExpirationsCount()));
        summaryItem.put("generatedAt", str(generatedAt));
        return summaryItem;
    }

    private static Map<String, AttributeValue> toUserMetricsItem(
            String pk,
            String rankingPk,
            PeriodKey periodKey,
            UsersMart.UserMetrics metrics,
            String generatedAt) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str("USER#" + metrics.userId().value()));
        item.put(AnalyticsTable.GSI1_PK, str(rankingPk));
        item.put(AnalyticsTable.GSI1_SK, str(String.format("%010d#%s", metrics.ridesCount(), metrics.userId().value())));
        item.put("periodType", str(periodKey.periodType().name()));
        item.put("period", str(periodKey.period()));
        item.put("userId", str(metrics.userId().value()));
        item.put("role", str(metrics.role().wireValue()));
        item.put("reservationsCount", num(metrics.reservationsCount()));
        item.put("cancellationsCount", num(metrics.cancellationsCount()));
        item.put("expirationsCount", num(metrics.expirationsCount()));
        item.put("ridesCount", num(metrics.ridesCount()));
        item.put("totalDurationSeconds", num(metrics.totalDurationSeconds()));
        item.put("totalDistanceKm", num(metrics.totalDistanceKm()));
        item.put("totalSpendEur", num(metrics.totalSpendEur()));
        item.put("isActive", bool(metrics.isActive()));
        if (metrics.lastActivityAt() != null)
            item.put("lastActivityAt", str(UTC_ISO_MILLIS.format(metrics.lastActivityAt())));
        item.put("generatedAt", str(generatedAt));
        return item;
    }

    @Override
    public void saveSummary(SummarySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String pk = AnalyticsTable.DM_SUMMARY_PREFIX
                + snapshot.periodKey().periodType().name() + "#" + snapshot.periodKey().period();
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put(AnalyticsTable.PK, str(pk));
        item.put(AnalyticsTable.SK, str("SUMMARY#META"));
        item.put("periodType", str(snapshot.periodKey().periodType().name()));
        item.put("period", str(snapshot.periodKey().period()));
        item.put("generatedAt", str(UTC_ISO_MILLIS.format(snapshot.generatedAt())));
        item.put("fleet", AttributeValue.fromM(Map.of(
                "totalVehicles", num(snapshot.fleet().totalVehicles()),
                "available", num(snapshot.fleet().available()),
                "reserved", num(snapshot.fleet().reserved()),
                "inUse", num(snapshot.fleet().inUse()),
                "lowBattery", num(snapshot.fleet().lowBattery()),
                "withdrawn", num(snapshot.fleet().withdrawn()),
                "retired", num(snapshot.fleet().retired()))));
        item.put("users", AttributeValue.fromM(Map.of(
                "registeredUsersCount", num(snapshot.users().registeredUsersCount()),
                "activeUsersCount", num(snapshot.users().activeUsersCount()))));
        item.put("reservations", AttributeValue.fromM(Map.of(
                "createdCount", num(snapshot.reservations().createdCount()),
                "expiredCount", num(snapshot.reservations().expiredCount()),
                "cancelledCount", num(snapshot.reservations().cancelledCount()),
                "expirationRate", num(snapshot.reservations().expirationRate()),
                "unusedRate", num(snapshot.reservations().unusedRate()))));
        item.put("rides", AttributeValue.fromM(Map.of(
                "totalRidesCount", num(snapshot.rides().totalRidesCount()),
                "avgDurationMinutes", num(snapshot.rides().avgDurationMinutes()),
                "avgCostEur", num(snapshot.rides().avgCostEur()),
                "totalRevenueEur", num(snapshot.rides().totalRevenueEur()))));
        item.put("maintenance", AttributeValue.fromM(Map.of(
                "lowBatteryPendingCount", num(snapshot.maintenance().lowBatteryPendingCount()),
                "withdrawnPendingCount", num(snapshot.maintenance().withdrawnPendingCount()),
                "completedOrdersCount", num(snapshot.maintenance().completedOrdersCount()),
                "mttrHours", num(snapshot.maintenance().mttrHours()))));
        item.put("operations", AttributeValue.fromM(Map.of(
                "ordersCreatedCount", num(snapshot.operations().ordersCreatedCount()),
                "ordersCompletedCount", num(snapshot.operations().ordersCompletedCount()),
                "ordersPendingCount", num(snapshot.operations().ordersPendingCount()),
                "avgDelaySeconds", num(snapshot.operations().avgDelaySeconds()))));
        item.put("demand", AttributeValue.fromM(Map.of(
                "activeHotspotsCount", num(snapshot.demand().activeHotspotsCount()),
                "totalDemandSignals", num(snapshot.demand().totalDemandSignals()))));
        putItem(item);
    }

    @Override
    public void saveLatestPeriod(PeriodKey periodKey) {
        Objects.requireNonNull(periodKey, "periodKey");
        Map<String, AttributeValue> item = Map.of(
                AnalyticsTable.PK, str(AnalyticsTable.META_LATEST_PERIOD_PREFIX + periodKey.periodType().name()),
                AnalyticsTable.SK, str("LATEST"),
                "periodType", str(periodKey.periodType().name()),
                "period", str(periodKey.period()));
        putItem(item);
    }

    private void putItem(Map<String, AttributeValue> item) {
        try {
            dynamoDb.putItem(PutItemRequest.builder().tableName(tableName).item(item).build());
        } catch (SdkException exception) {
            throw new StorageUnavailableException("DynamoDB putItem failed on table " + tableName, exception);
        }
    }

    private static AttributeValue str(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue num(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    private static AttributeValue num(double value) {
        return AttributeValue.fromN(Double.toString(value));
    }

    private static AttributeValue bool(boolean value) {
        return AttributeValue.fromBool(value);
    }
}
