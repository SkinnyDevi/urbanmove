package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/** Adaptador S3 para escritura de los 7 Data Marts en curated/domain=<domain>/. */
public final class S3CuratedMartWriter implements CuratedMartWriter {

    private static final String JSON_CONTENT_TYPE = "application/json";
    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final S3Client s3;
    private final String bucket;
    private final ObjectMapper json;

    public S3CuratedMartWriter(S3Client s3, String bucket, ObjectMapper json) {
        this.s3 = Objects.requireNonNull(s3, "s3");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public void writeDemand(DemandMart mart) {
        Objects.requireNonNull(mart, "mart");
        ObjectNode body = toJson(mart);
        boolean isRollup = mart.grain() == DemandMart.DemandGrain.ZONE_HOUR;
        String latestFile = isRollup ? "latest_zone_hour.json" : "latest.json";
        String datedFile = isRollup ? "dm_demand_zone_hour.json" : "dm_demand.json";
        writeMart("demand", mart.generatedAt(), latestFile, datedFile, body);
    }

    @Override
    public void writeFleet(FleetMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart("fleet", mart.snapshotAt(), "latest.json", "dm_fleet.json", toJson(mart));
    }

    @Override
    public void writeMaintenance(MaintenanceMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart(
                "maintenance",
                mart.generatedAt(),
                "latest.json",
                periodicFileName("dm_maintenance", mart.periodKey()),
                toJson(mart));
    }

    @Override
    public void writeOperations(OperationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart(
                "operations",
                mart.generatedAt(),
                "latest.json",
                periodicFileName("dm_operations", mart.periodKey()),
                toJson(mart));
    }

    @Override
    public void writeRides(RidesMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart(
                "rides",
                mart.generatedAt(),
                "latest.json",
                periodicFileName("dm_rides", mart.periodKey()),
                toJson(mart));
    }

    @Override
    public void writeReservations(ReservationsMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart(
                "reservations",
                mart.generatedAt(),
                "latest.json",
                periodicFileName("dm_reservations", mart.periodKey()),
                toJson(mart));
    }

    @Override
    public void writeUsers(UsersMart mart) {
        Objects.requireNonNull(mart, "mart");
        writeMart(
                "users",
                mart.generatedAt(),
                "latest.json",
                periodicFileName("dm_users", mart.periodKey()),
                toJson(mart));
    }

    ObjectNode toJson(DemandMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_demand");
        root.put("grain", mart.grain().name());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ObjectNode thresholds = root.putObject("thresholds");
        thresholds.put("hotspotMaxAvailable", mart.thresholds().hotspotMaxAvailable());
        thresholds.put("hotspotMinSignals", mart.thresholds().hotspotMinSignals());
        thresholds.put("surplusMinAvailable", mart.thresholds().surplusMinAvailable());

        ArrayNode items = root.putArray("items");
        for (DemandMart.DemandSlot slot : mart.items()) {
            ObjectNode item = items.addObject();
            ObjectNode timeSlot = item.putObject("timeSlot");
            timeSlot.put("start", UTC_ISO_MILLIS.format(slot.start()));
            timeSlot.put("end", UTC_ISO_MILLIS.format(slot.end()));
            item.put("zoneId", slot.zoneId().value());
            if (slot.vehicleType() == null)
                item.putNull("vehicleType");
            else
                item.put("vehicleType", slot.vehicleType().name());
            item.put("availableAtEnd", slot.availableAtEnd());
            item.put("demandSignals", slot.demandSignals());
            item.put("reservationsCount", slot.reservationsCount());
            item.put("directRidesCount", slot.directRidesCount());
            item.put("hotspot", slot.hotspot());
            item.put("balanceStatus", slot.balanceStatus().name());
            if (slot.deficitAmount() != null)
                item.put("deficitAmount", slot.deficitAmount());
            if (slot.surplusAmount() != null)
                item.put("surplusAmount", slot.surplusAmount());
        }
        return root;
    }

    ObjectNode toJson(FleetMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_fleet");
        root.put("snapshotAt", UTC_ISO_MILLIS.format(mart.snapshotAt()));
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (FleetMart.FleetStateBreakdown breakdown : mart.items()) {
            ObjectNode item = items.addObject();
            if (breakdown.zoneId().isPresent())
                item.put("zoneId", breakdown.zoneId().asNullableValue());
            else
                item.putNull("zoneId");
            item.put("vehicleType", breakdown.vehicleType().name());
            item.put("availableCount", breakdown.availableCount());
            item.put("reservedCount", breakdown.reservedCount());
            item.put("inUseCount", breakdown.inUseCount());
            item.put("lowBatteryCount", breakdown.lowBatteryCount());
            item.put("withdrawnCount", breakdown.withdrawnCount());
            item.put("chargingCount", breakdown.chargingCount());
            item.put("repairingCount", breakdown.repairingCount());
            item.put("readyForServiceCount", breakdown.readyForServiceCount());
            item.put("retiredCount", breakdown.retiredCount());
            item.put("totalCount", breakdown.totalCount());
            item.put("activeFleetCount", breakdown.activeFleetCount());
        }
        return root;
    }

    ObjectNode toJson(MaintenanceMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_maintenance");
        root.put("periodType", mart.periodKey().periodType().name());
        root.put("period", mart.periodKey().period());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (MaintenanceMart.MaintenanceMetrics metrics : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("zoneId", metrics.zoneId().value());
            item.put("vehicleType", metrics.vehicleType().name());
            item.put("lowBatteryAlertsCount", metrics.lowBatteryAlertsCount());
            item.put("lowBatteryPendingCount", metrics.lowBatteryPendingCount());
            item.put("withdrawnPendingCount", metrics.withdrawnPendingCount());

            ObjectNode reasons = item.putObject("withdrawalsByReason");
            reasons.put("LOW_BATTERY", metrics.withdrawalsByReason().lowBattery());
            reasons.put("BREAKDOWN", metrics.withdrawalsByReason().breakdown());
            reasons.put("EXCESS_USAGE", metrics.withdrawalsByReason().excessUsage());
            reasons.put("INSPECTION", metrics.withdrawalsByReason().inspection());
            reasons.put("VANDALISM", metrics.withdrawalsByReason().vandalism());

            item.put("completedOrdersCount", metrics.completedOrdersCount());
            ObjectNode works = item.putObject("completedByWork");
            works.put("RECHARGE", metrics.completedByWork().recharge());
            works.put("REPAIR", metrics.completedByWork().repair());
            works.put("INSPECTION", metrics.completedByWork().inspection());

            item.put("totalOutOfServiceSeconds", metrics.totalOutOfServiceSeconds());
            item.put("mttrSeconds", metrics.mttrSeconds());
            item.put("mttrHours", metrics.mttrHours());
        }
        return root;
    }

    ObjectNode toJson(OperationsMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_operations");
        root.put("periodType", mart.periodKey().periodType().name());
        root.put("period", mart.periodKey().period());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (OperationsMart.OperationsMetrics metrics : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("sourceZoneId", metrics.sourceZoneId().value());
            item.put("targetZoneId", metrics.targetZoneId().value());
            item.put("vehicleType", metrics.vehicleType().name());
            item.put("strategy", metrics.strategy().name());
            item.put("ordersCreatedCount", metrics.ordersCreatedCount());
            item.put("ordersCompletedCount", metrics.ordersCompletedCount());
            item.put("ordersPendingCount", metrics.ordersPendingCount());
            item.put("completionRate", metrics.completionRate());
            item.put("plannedVehiclesCount", metrics.plannedVehiclesCount());
            item.put("movedVehiclesCount", metrics.movedVehiclesCount());
            item.put("totalExecutionSeconds", metrics.totalExecutionSeconds());
            item.put("avgExecutionSeconds", metrics.avgExecutionSeconds());
            item.put("totalDelaySeconds", metrics.totalDelaySeconds());
            item.put("avgDelaySeconds", metrics.avgDelaySeconds());
            item.put("onTimeOrdersCount", metrics.onTimeOrdersCount());
            item.put("onTimeRate", metrics.onTimeRate());
        }
        return root;
    }

    ObjectNode toJson(RidesMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_rides");
        root.put("periodType", mart.periodKey().periodType().name());
        root.put("period", mart.periodKey().period());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (RidesMart.RideMetrics metrics : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("originZoneId", metrics.originZoneId().value());
            item.put("destinationZoneId", metrics.destinationZoneId().value());
            item.put("vehicleType", metrics.vehicleType().name());
            item.put("timeSlotLabel", metrics.timeSlotLabel());
            item.put("ridesCount", metrics.ridesCount());
            item.put("totalDurationSeconds", metrics.totalDurationSeconds());
            item.put("avgDurationSeconds", metrics.avgDurationSeconds());
            item.put("avgDurationMinutes", metrics.avgDurationMinutes());
            if (metrics.totalDistanceKm() != null)
                item.put("totalDistanceKm", metrics.totalDistanceKm());
            if (metrics.avgDistanceKm() == null)
                item.putNull("avgDistanceKm");
            else
                item.put("avgDistanceKm", metrics.avgDistanceKm());
            item.put("totalRevenueEur", metrics.totalRevenueEur());
            item.put("avgCostEur", metrics.avgCostEur());
        }
        return root;
    }

    ObjectNode toJson(ReservationsMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_reservations");
        root.put("periodType", mart.periodKey().periodType().name());
        root.put("period", mart.periodKey().period());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (ReservationsMart.ReservationMetrics metrics : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("zoneId", metrics.zoneId().value());
            item.put("vehicleType", metrics.vehicleType().name());
            item.put("createdCount", metrics.createdCount());
            item.put("convertedCount", metrics.convertedCount());
            item.put("cancelledCount", metrics.cancelledCount());
            item.put("expiredCount", metrics.expiredCount());
            item.put("unusedCount", metrics.unusedCount());
            item.put("expirationRate", metrics.expirationRate());
            item.put("cancellationRate", metrics.cancellationRate());
            item.put("unusedRate", metrics.unusedRate());
            item.put("conversionRate", metrics.conversionRate());
            if (metrics.avgReservationLeadSeconds() == null)
                item.putNull("avgReservationLeadSeconds");
            else
                item.put("avgReservationLeadSeconds", metrics.avgReservationLeadSeconds());
        }
        return root;
    }

    ObjectNode toJson(UsersMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_users");
        root.put("periodType", mart.periodKey().periodType().name());
        root.put("period", mart.periodKey().period());
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ObjectNode summary = root.putObject("summary");
        summary.put("registeredUsersCount", mart.summary().registeredUsersCount());
        summary.put("activeUsersCount", mart.summary().activeUsersCount());
        summary.put("totalRidesCount", mart.summary().totalRidesCount());
        summary.put("totalCancellationsCount", mart.summary().totalCancellationsCount());
        summary.put("totalExpirationsCount", mart.summary().totalExpirationsCount());

        ArrayNode items = root.putArray("items");
        for (UsersMart.UserMetrics metrics : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("userId", metrics.userId().value());
            item.put("role", metrics.role().wireValue());
            item.put("reservationsCount", metrics.reservationsCount());
            item.put("cancellationsCount", metrics.cancellationsCount());
            item.put("expirationsCount", metrics.expirationsCount());
            item.put("ridesCount", metrics.ridesCount());
            item.put("totalDurationSeconds", metrics.totalDurationSeconds());
            item.put("totalDistanceKm", metrics.totalDistanceKm());
            item.put("totalSpendEur", metrics.totalSpendEur());
            item.put("isActive", metrics.isActive());
            if (metrics.lastActivityAt() == null)
                item.putNull("lastActivityAt");
            else
                item.put("lastActivityAt", UTC_ISO_MILLIS.format(metrics.lastActivityAt()));
        }
        return root;
    }

    private void writeMart(
            String domain, Instant partitionInstant, String latestFile, String datedFile, ObjectNode payload) {
        String serialized = serialize(payload);
        String latestKey = "curated/domain=" + domain + "/" + latestFile;
        String datedKey = datePrefix(domain, partitionInstant) + datedFile;
        putJsonObject(latestKey, serialized);
        putJsonObject(datedKey, serialized);
    }

    private String serialize(ObjectNode payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new StorageUnavailableException("Failed to serialize curated mart JSON", exception);
        }
    }

    private void putJsonObject(String key, String content) {
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(JSON_CONTENT_TYPE)
                .build();
        try {
            s3.putObject(request, RequestBody.fromString(content, StandardCharsets.UTF_8));
        } catch (SdkException exception) {
            throw new StorageUnavailableException("S3 putObject failed for curated key " + key, exception);
        }
    }

    private static String datePrefix(String domain, Instant instant) {
        ZonedDateTime utc = instant.atZone(ZoneOffset.UTC);
        return String.format(
                "curated/domain=%s/year=%04d/month=%02d/day=%02d/",
                domain, utc.getYear(), utc.getMonthValue(), utc.getDayOfMonth());
    }

    private static String periodicFileName(String martName, PeriodKey periodKey) {
        return martName + "_" + periodKey.periodType().name() + "_" + periodKey.period() + ".json";
    }
}
