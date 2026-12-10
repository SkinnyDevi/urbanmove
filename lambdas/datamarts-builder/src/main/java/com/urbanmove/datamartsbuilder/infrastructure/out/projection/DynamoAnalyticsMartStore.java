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
        for (DemandMart.DemandSlot slot : mart.items()) {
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
            if (slot.vehicleType() != null) {
                item.put("vehicleType", str(slot.vehicleType().name()));
            }
            item.put("availableAtEnd", num(slot.availableAtEnd()));
            item.put("demandSignals", num(slot.demandSignals()));
            item.put("reservationsCount", num(slot.reservationsCount()));
            item.put("directRidesCount", num(slot.directRidesCount()));
            item.put("hotspot", bool(slot.hotspot()));
            item.put("balanceStatus", str(slot.balanceStatus().name()));
            if (slot.deficitAmount() != null) {
                item.put("deficitAmount", num(slot.deficitAmount()));
            }
            if (slot.surplusAmount() != null) {
                item.put("surplusAmount", num(slot.surplusAmount()));
            }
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
            putItem(item);
        }
    }

    @Override
    public void saveFleet(FleetMart mart) {
        Objects.requireNonNull(mart, "mart");
        String snapshotAt = UTC_ISO_MILLIS.format(mart.snapshotAt());
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (FleetMart.FleetStateBreakdown b : mart.items()) {
            String zoneSegment = b.zoneId().isPresent() ? b.zoneId().asNullableValue() : "NONE";
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(AnalyticsTable.DM_FLEET_CURRENT));
            item.put(AnalyticsTable.SK, str("ZONE#" + zoneSegment + "#TYPE#" + b.vehicleType().name()));
            if (b.zoneId().isPresent()) {
                item.put("zoneId", str(b.zoneId().asNullableValue()));
            }
            item.put("vehicleType", str(b.vehicleType().name()));
            item.put("availableCount", num(b.availableCount()));
            item.put("reservedCount", num(b.reservedCount()));
            item.put("inUseCount", num(b.inUseCount()));
            item.put("lowBatteryCount", num(b.lowBatteryCount()));
            item.put("withdrawnCount", num(b.withdrawnCount()));
            item.put("chargingCount", num(b.chargingCount()));
            item.put("repairingCount", num(b.repairingCount()));
            item.put("readyForServiceCount", num(b.readyForServiceCount()));
            item.put("retiredCount", num(b.retiredCount()));
            item.put("totalCount", num(b.totalCount()));
            item.put("activeFleetCount", num(b.activeFleetCount()));
            item.put("snapshotAt", str(snapshotAt));
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
    }

    @Override
    public void saveMaintenance(MaintenanceMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_MAINTENANCE_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (MaintenanceMart.MaintenanceMetrics m : mart.items()) {
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(pk));
            item.put(AnalyticsTable.SK, str("ZONE#" + m.zoneId().value() + "#TYPE#" + m.vehicleType().name()));
            item.put("periodType", str(mart.periodKey().periodType().name()));
            item.put("period", str(mart.periodKey().period()));
            item.put("zoneId", str(m.zoneId().value()));
            item.put("vehicleType", str(m.vehicleType().name()));
            item.put("lowBatteryAlertsCount", num(m.lowBatteryAlertsCount()));
            item.put("lowBatteryPendingCount", num(m.lowBatteryPendingCount()));
            item.put("withdrawnPendingCount", num(m.withdrawnPendingCount()));
            item.put("withdrawalsByReason", AttributeValue.fromM(Map.of(
                    "LOW_BATTERY", num(m.withdrawalsByReason().lowBattery()),
                    "BREAKDOWN", num(m.withdrawalsByReason().breakdown()),
                    "EXCESS_USAGE", num(m.withdrawalsByReason().excessUsage()),
                    "INSPECTION", num(m.withdrawalsByReason().inspection()),
                    "VANDALISM", num(m.withdrawalsByReason().vandalism()))));
            item.put("completedOrdersCount", num(m.completedOrdersCount()));
            item.put("completedByWork", AttributeValue.fromM(Map.of(
                    "RECHARGE", num(m.completedByWork().recharge()),
                    "REPAIR", num(m.completedByWork().repair()),
                    "INSPECTION", num(m.completedByWork().inspection()))));
            item.put("totalOutOfServiceSeconds", num(m.totalOutOfServiceSeconds()));
            item.put("mttrSeconds", num(m.mttrSeconds()));
            item.put("mttrHours", num(m.mttrHours()));
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
    }

    @Override
    public void saveOperations(OperationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_OPERATIONS_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (OperationsMart.OperationsMetrics m : mart.items()) {
            String sk = "ROUTE#" + m.sourceZoneId().value() + "#" + m.targetZoneId().value()
                    + "#TYPE#" + m.vehicleType().name() + "#" + m.strategy().name();
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(pk));
            item.put(AnalyticsTable.SK, str(sk));
            item.put("periodType", str(mart.periodKey().periodType().name()));
            item.put("period", str(mart.periodKey().period()));
            item.put("sourceZoneId", str(m.sourceZoneId().value()));
            item.put("targetZoneId", str(m.targetZoneId().value()));
            item.put("vehicleType", str(m.vehicleType().name()));
            item.put("strategy", str(m.strategy().name()));
            item.put("ordersCreatedCount", num(m.ordersCreatedCount()));
            item.put("ordersCompletedCount", num(m.ordersCompletedCount()));
            item.put("ordersPendingCount", num(m.ordersPendingCount()));
            item.put("completionRate", num(m.completionRate()));
            item.put("plannedVehiclesCount", num(m.plannedVehiclesCount()));
            item.put("movedVehiclesCount", num(m.movedVehiclesCount()));
            item.put("totalExecutionSeconds", num(m.totalExecutionSeconds()));
            item.put("avgExecutionSeconds", num(m.avgExecutionSeconds()));
            item.put("totalDelaySeconds", num(m.totalDelaySeconds()));
            item.put("avgDelaySeconds", num(m.avgDelaySeconds()));
            item.put("onTimeOrdersCount", num(m.onTimeOrdersCount()));
            item.put("onTimeRate", num(m.onTimeRate()));
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
    }

    @Override
    public void saveRides(RidesMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_RIDES_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (RidesMart.RideMetrics m : mart.items()) {
            String sk = "OD#" + m.originZoneId().value() + "#" + m.destinationZoneId().value()
                    + "#SLOT#" + m.timeSlotLabel() + "#TYPE#" + m.vehicleType().name();
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(pk));
            item.put(AnalyticsTable.SK, str(sk));
            item.put("periodType", str(mart.periodKey().periodType().name()));
            item.put("period", str(mart.periodKey().period()));
            item.put("originZoneId", str(m.originZoneId().value()));
            item.put("destinationZoneId", str(m.destinationZoneId().value()));
            item.put("vehicleType", str(m.vehicleType().name()));
            item.put("timeSlotLabel", str(m.timeSlotLabel()));
            item.put("ridesCount", num(m.ridesCount()));
            item.put("totalDurationSeconds", num(m.totalDurationSeconds()));
            item.put("avgDurationSeconds", num(m.avgDurationSeconds()));
            item.put("avgDurationMinutes", num(m.avgDurationMinutes()));
            if (m.totalDistanceKm() != null) {
                item.put("totalDistanceKm", num(m.totalDistanceKm()));
            }
            if (m.avgDistanceKm() != null) {
                item.put("avgDistanceKm", num(m.avgDistanceKm()));
            }
            item.put("totalRevenueEur", num(m.totalRevenueEur()));
            item.put("avgCostEur", num(m.avgCostEur()));
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
    }

    @Override
    public void saveReservations(ReservationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        String pk = AnalyticsTable.DM_RESERVATIONS_PREFIX
                + mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());
        for (ReservationsMart.ReservationMetrics m : mart.items()) {
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(pk));
            item.put(AnalyticsTable.SK, str("ZONE#" + m.zoneId().value() + "#TYPE#" + m.vehicleType().name()));
            item.put("periodType", str(mart.periodKey().periodType().name()));
            item.put("period", str(mart.periodKey().period()));
            item.put("zoneId", str(m.zoneId().value()));
            item.put("vehicleType", str(m.vehicleType().name()));
            item.put("createdCount", num(m.createdCount()));
            item.put("convertedCount", num(m.convertedCount()));
            item.put("cancelledCount", num(m.cancelledCount()));
            item.put("expiredCount", num(m.expiredCount()));
            item.put("unusedCount", num(m.unusedCount()));
            item.put("expirationRate", num(m.expirationRate()));
            item.put("cancellationRate", num(m.cancellationRate()));
            item.put("unusedRate", num(m.unusedRate()));
            item.put("conversionRate", num(m.conversionRate()));
            if (m.avgReservationLeadSeconds() != null) {
                item.put("avgReservationLeadSeconds", num(m.avgReservationLeadSeconds()));
            }
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
    }

    @Override
    public void saveUsers(UsersMart mart) {
        Objects.requireNonNull(mart, "mart");
        String periodSuffix = mart.periodKey().periodType().name() + "#" + mart.periodKey().period();
        String pk = AnalyticsTable.DM_USERS_PREFIX + periodSuffix;
        String generatedAt = UTC_ISO_MILLIS.format(mart.generatedAt());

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
        putItem(summaryItem);

        String rankingPk = AnalyticsTable.DM_USERS_RANKING_PREFIX + periodSuffix;
        for (UsersMart.UserMetrics m : mart.items()) {
            Map<String, AttributeValue> item = new LinkedHashMap<>();
            item.put(AnalyticsTable.PK, str(pk));
            item.put(AnalyticsTable.SK, str("USER#" + m.userId().value()));
            item.put(AnalyticsTable.GSI1_PK, str(rankingPk));
            item.put(AnalyticsTable.GSI1_SK, str(String.format("%010d#%s", m.ridesCount(), m.userId().value())));
            item.put("periodType", str(mart.periodKey().periodType().name()));
            item.put("period", str(mart.periodKey().period()));
            item.put("userId", str(m.userId().value()));
            item.put("role", str(m.role().wireValue()));
            item.put("reservationsCount", num(m.reservationsCount()));
            item.put("cancellationsCount", num(m.cancellationsCount()));
            item.put("expirationsCount", num(m.expirationsCount()));
            item.put("ridesCount", num(m.ridesCount()));
            item.put("totalDurationSeconds", num(m.totalDurationSeconds()));
            item.put("totalDistanceKm", num(m.totalDistanceKm()));
            item.put("totalSpendEur", num(m.totalSpendEur()));
            item.put("isActive", bool(m.isActive()));
            if (m.lastActivityAt() != null) {
                item.put("lastActivityAt", str(UTC_ISO_MILLIS.format(m.lastActivityAt())));
            }
            item.put("generatedAt", str(generatedAt));
            putItem(item);
        }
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
        } catch (SdkException e) {
            throw new StorageUnavailableException("DynamoDB putItem failed on table " + tableName, e);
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
