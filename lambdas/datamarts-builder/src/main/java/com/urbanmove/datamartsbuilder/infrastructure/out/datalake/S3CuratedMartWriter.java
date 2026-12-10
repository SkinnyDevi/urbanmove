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
            if (slot.vehicleType() == null) {
                item.putNull("vehicleType");
            } else {
                item.put("vehicleType", slot.vehicleType().name());
            }
            item.put("availableAtEnd", slot.availableAtEnd());
            item.put("demandSignals", slot.demandSignals());
            item.put("reservationsCount", slot.reservationsCount());
            item.put("directRidesCount", slot.directRidesCount());
            item.put("hotspot", slot.hotspot());
            item.put("balanceStatus", slot.balanceStatus().name());
            if (slot.deficitAmount() != null) {
                item.put("deficitAmount", slot.deficitAmount());
            }
            if (slot.surplusAmount() != null) {
                item.put("surplusAmount", slot.surplusAmount());
            }
        }
        return root;
    }

    ObjectNode toJson(FleetMart mart) {
        ObjectNode root = json.createObjectNode();
        root.put("mart", "dm_fleet");
        root.put("snapshotAt", UTC_ISO_MILLIS.format(mart.snapshotAt()));
        root.put("generatedAt", UTC_ISO_MILLIS.format(mart.generatedAt()));

        ArrayNode items = root.putArray("items");
        for (FleetMart.FleetStateBreakdown b : mart.items()) {
            ObjectNode item = items.addObject();
            if (b.zoneId().isPresent()) {
                item.put("zoneId", b.zoneId().asNullableValue());
            } else {
                item.putNull("zoneId");
            }
            item.put("vehicleType", b.vehicleType().name());
            item.put("availableCount", b.availableCount());
            item.put("reservedCount", b.reservedCount());
            item.put("inUseCount", b.inUseCount());
            item.put("lowBatteryCount", b.lowBatteryCount());
            item.put("withdrawnCount", b.withdrawnCount());
            item.put("chargingCount", b.chargingCount());
            item.put("repairingCount", b.repairingCount());
            item.put("readyForServiceCount", b.readyForServiceCount());
            item.put("retiredCount", b.retiredCount());
            item.put("totalCount", b.totalCount());
            item.put("activeFleetCount", b.activeFleetCount());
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
        for (MaintenanceMart.MaintenanceMetrics m : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("zoneId", m.zoneId().value());
            item.put("vehicleType", m.vehicleType().name());
            item.put("lowBatteryAlertsCount", m.lowBatteryAlertsCount());
            item.put("lowBatteryPendingCount", m.lowBatteryPendingCount());
            item.put("withdrawnPendingCount", m.withdrawnPendingCount());

            ObjectNode reasons = item.putObject("withdrawalsByReason");
            reasons.put("LOW_BATTERY", m.withdrawalsByReason().lowBattery());
            reasons.put("BREAKDOWN", m.withdrawalsByReason().breakdown());
            reasons.put("EXCESS_USAGE", m.withdrawalsByReason().excessUsage());
            reasons.put("INSPECTION", m.withdrawalsByReason().inspection());
            reasons.put("VANDALISM", m.withdrawalsByReason().vandalism());

            item.put("completedOrdersCount", m.completedOrdersCount());
            ObjectNode works = item.putObject("completedByWork");
            works.put("RECHARGE", m.completedByWork().recharge());
            works.put("REPAIR", m.completedByWork().repair());
            works.put("INSPECTION", m.completedByWork().inspection());

            item.put("totalOutOfServiceSeconds", m.totalOutOfServiceSeconds());
            item.put("mttrSeconds", m.mttrSeconds());
            item.put("mttrHours", m.mttrHours());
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
        for (OperationsMart.OperationsMetrics m : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("sourceZoneId", m.sourceZoneId().value());
            item.put("targetZoneId", m.targetZoneId().value());
            item.put("vehicleType", m.vehicleType().name());
            item.put("strategy", m.strategy().name());
            item.put("ordersCreatedCount", m.ordersCreatedCount());
            item.put("ordersCompletedCount", m.ordersCompletedCount());
            item.put("ordersPendingCount", m.ordersPendingCount());
            item.put("completionRate", m.completionRate());
            item.put("plannedVehiclesCount", m.plannedVehiclesCount());
            item.put("movedVehiclesCount", m.movedVehiclesCount());
            item.put("totalExecutionSeconds", m.totalExecutionSeconds());
            item.put("avgExecutionSeconds", m.avgExecutionSeconds());
            item.put("totalDelaySeconds", m.totalDelaySeconds());
            item.put("avgDelaySeconds", m.avgDelaySeconds());
            item.put("onTimeOrdersCount", m.onTimeOrdersCount());
            item.put("onTimeRate", m.onTimeRate());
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
        for (RidesMart.RideMetrics m : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("originZoneId", m.originZoneId().value());
            item.put("destinationZoneId", m.destinationZoneId().value());
            item.put("vehicleType", m.vehicleType().name());
            item.put("timeSlotLabel", m.timeSlotLabel());
            item.put("ridesCount", m.ridesCount());
            item.put("totalDurationSeconds", m.totalDurationSeconds());
            item.put("avgDurationSeconds", m.avgDurationSeconds());
            item.put("avgDurationMinutes", m.avgDurationMinutes());
            if (m.totalDistanceKm() != null) {
                item.put("totalDistanceKm", m.totalDistanceKm());
            }
            if (m.avgDistanceKm() == null) {
                item.putNull("avgDistanceKm");
            } else {
                item.put("avgDistanceKm", m.avgDistanceKm());
            }
            item.put("totalRevenueEur", m.totalRevenueEur());
            item.put("avgCostEur", m.avgCostEur());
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
        for (ReservationsMart.ReservationMetrics m : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("zoneId", m.zoneId().value());
            item.put("vehicleType", m.vehicleType().name());
            item.put("createdCount", m.createdCount());
            item.put("convertedCount", m.convertedCount());
            item.put("cancelledCount", m.cancelledCount());
            item.put("expiredCount", m.expiredCount());
            item.put("unusedCount", m.unusedCount());
            item.put("expirationRate", m.expirationRate());
            item.put("cancellationRate", m.cancellationRate());
            item.put("unusedRate", m.unusedRate());
            item.put("conversionRate", m.conversionRate());
            if (m.avgReservationLeadSeconds() == null) {
                item.putNull("avgReservationLeadSeconds");
            } else {
                item.put("avgReservationLeadSeconds", m.avgReservationLeadSeconds());
            }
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
        for (UsersMart.UserMetrics m : mart.items()) {
            ObjectNode item = items.addObject();
            item.put("userId", m.userId().value());
            item.put("role", m.role().wireValue());
            item.put("reservationsCount", m.reservationsCount());
            item.put("cancellationsCount", m.cancellationsCount());
            item.put("expirationsCount", m.expirationsCount());
            item.put("ridesCount", m.ridesCount());
            item.put("totalDurationSeconds", m.totalDurationSeconds());
            item.put("totalDistanceKm", m.totalDistanceKm());
            item.put("totalSpendEur", m.totalSpendEur());
            item.put("isActive", m.isActive());
            if (m.lastActivityAt() == null) {
                item.putNull("lastActivityAt");
            } else {
                item.put("lastActivityAt", UTC_ISO_MILLIS.format(m.lastActivityAt()));
            }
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
        } catch (JsonProcessingException e) {
            throw new StorageUnavailableException("Failed to serialize curated mart JSON", e);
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
        } catch (SdkException e) {
            throw new StorageUnavailableException("S3 putObject failed for curated key " + key, e);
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
