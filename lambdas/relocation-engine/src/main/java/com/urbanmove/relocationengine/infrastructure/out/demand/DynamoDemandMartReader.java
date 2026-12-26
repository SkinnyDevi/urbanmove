package com.urbanmove.relocationengine.infrastructure.out.demand;

import com.urbanmove.relocationengine.architecture.model.ParseResult;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandThresholds;
import com.urbanmove.relocationengine.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.relocationengine.architecture.ports.out.demand.DemandMartReader;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** DynamoDB adapter reading {@code dm_demand} ({@code ZONE_HOUR_TYPE}) snapshots from {@code urbanmove-analytics}. */
public final class DynamoDemandMartReader implements DemandMartReader {

    private static final String PK_ATTR = "pk";
    private static final String DEMAND_HOUR_PREFIX = "DM_DEMAND#HOUR#";
    private static final String ROLLUP_GRAIN = "ZONE_HOUR";
    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDbClient;
    private final String tableName;
    private final int targetAvailableVehicles;
    private final int surplusReserve;

    public DynamoDemandMartReader(
            DynamoDbClient dynamoDbClient,
            String tableName,
            int targetAvailableVehicles,
            int surplusReserve) {
        this.dynamoDbClient = Objects.requireNonNull(dynamoDbClient, "dynamoDbClient");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.targetAvailableVehicles = targetAvailableVehicles;
        this.surplusReserve = surplusReserve;
    }

    @Override
    public Optional<DemandSnapshot> findByHourStart(Instant hourStart) {
        Objects.requireNonNull(hourStart, "hourStart");
        String partitionKey = DEMAND_HOUR_PREFIX + UTC_ISO_MILLIS.format(hourStart);
        List<Map<String, AttributeValue>> items = queryPartition(partitionKey);
        return toSnapshot(hourStart, items);
    }

    @Override
    public Optional<DemandSnapshot> findLatest() {
        return findLatestHourStart().flatMap(this::findByHourStart);
    }

    private List<Map<String, AttributeValue>> queryPartition(String partitionKey) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> exclusiveStartKey = null;
        try {
            do {
                QueryRequest.Builder requestBuilder = QueryRequest.builder()
                        .tableName(tableName)
                        .keyConditionExpression("#pk = :pk")
                        .expressionAttributeNames(Map.of("#pk", PK_ATTR))
                        .expressionAttributeValues(Map.of(":pk", AttributeValue.fromS(partitionKey)));
                if (exclusiveStartKey != null && !exclusiveStartKey.isEmpty())
                    requestBuilder.exclusiveStartKey(exclusiveStartKey);

                QueryResponse response = dynamoDbClient.query(requestBuilder.build());
                items.addAll(response.items());
                exclusiveStartKey = response.lastEvaluatedKey();
            } while (exclusiveStartKey != null && !exclusiveStartKey.isEmpty());
            return items;
        } catch (SdkException sdkException) {
            throw new StorageUnavailableException(
                    "DynamoDB query failed for partition " + partitionKey, sdkException);
        }
    }

    private Optional<Instant> findLatestHourStart() {
        Instant latestHour = null;
        Map<String, AttributeValue> exclusiveStartKey = null;
        try {
            do {
                ScanRequest.Builder requestBuilder = ScanRequest.builder()
                        .tableName(tableName)
                        .filterExpression("begins_with(#pk, :prefix)")
                        .projectionExpression("#pk")
                        .expressionAttributeNames(Map.of("#pk", PK_ATTR))
                        .expressionAttributeValues(Map.of(":prefix", AttributeValue.fromS(DEMAND_HOUR_PREFIX)));
                if (exclusiveStartKey != null && !exclusiveStartKey.isEmpty())
                    requestBuilder.exclusiveStartKey(exclusiveStartKey);

                ScanResponse response = dynamoDbClient.scan(requestBuilder.build());
                latestHour = maxHourStart(latestHour, response.items());
                exclusiveStartKey = response.lastEvaluatedKey();
            } while (exclusiveStartKey != null && !exclusiveStartKey.isEmpty());
            return Optional.ofNullable(latestHour);
        } catch (SdkException sdkException) {
            throw new StorageUnavailableException("DynamoDB scan failed while resolving latest dm_demand hour", sdkException);
        }
    }

    private static Instant maxHourStart(Instant currentLatest, List<Map<String, AttributeValue>> items) {
        Instant latest = currentLatest;
        for (Map<String, AttributeValue> item : items) {
            Optional<Instant> candidate = parseHourStartFromPk(optionalString(item, PK_ATTR));
            if (candidate.isPresent() && (latest == null || candidate.get().isAfter(latest)))
                latest = candidate.get();
        }
        return latest;
    }

    private static Optional<Instant> parseHourStartFromPk(String partitionKey) {
        if (partitionKey == null || !partitionKey.startsWith(DEMAND_HOUR_PREFIX))
            return Optional.empty();
        String suffix = partitionKey.substring(DEMAND_HOUR_PREFIX.length());
        try {
            return Optional.of(Instant.parse(suffix));
        } catch (DateTimeParseException parseException) {
            return Optional.empty();
        }
    }

    private Optional<DemandSnapshot> toSnapshot(Instant hourStart, List<Map<String, AttributeValue>> items) {
        List<Map<String, AttributeValue>> detailedItems = items.stream()
                .filter(DynamoDemandMartReader::isZoneHourTypeRow)
                .toList();
        if (detailedItems.isEmpty())
            return Optional.empty();

        List<DemandSlot> slots = detailedItems.stream()
                .map(DynamoDemandMartReader::toDemandSlot)
                .toList();
        Map<String, AttributeValue> firstItem = detailedItems.getFirst();
        TimeSlot window = slots.getFirst().timeSlot();
        DemandThresholds thresholds = readThresholds(firstItem);
        Instant generatedAt = readInstant(firstItem, "generatedAt", window.end());
        return Optional.of(new DemandSnapshot(window, thresholds, slots, generatedAt));
    }

    private static boolean isZoneHourTypeRow(Map<String, AttributeValue> item) {
        String grain = optionalString(item, "grain");
        if (ROLLUP_GRAIN.equals(grain))
            return false;
        String vehicleType = optionalString(item, "vehicleType");
        return vehicleType != null && !vehicleType.isBlank();
    }

    private static DemandSlot toDemandSlot(Map<String, AttributeValue> item) {
        Instant start = Instant.parse(requiredString(item, "timeSlotStart"));
        Instant end = Instant.parse(requiredString(item, "timeSlotEnd"));
        ZoneId zoneId = parseZoneId(requiredString(item, "zoneId"));
        VehicleType vehicleType = parseVehicleType(requiredString(item, "vehicleType"));
        int availableAtEnd = readInt(item, "availableAtEnd", 0);
        int demandSignals = readInt(item, "demandSignals", 0);
        int reservationsCount = readInt(item, "reservationsCount", 0);
        int directRidesCount = readInt(item, "directRidesCount", 0);
        boolean hotspot = readBoolean(item, "hotspot");
        DemandSlot.BalanceStatus balanceStatus =
                DemandSlot.BalanceStatus.valueOf(requiredString(item, "balanceStatus"));

        return new DemandSlot(
                new TimeSlot(start, end),
                zoneId,
                vehicleType,
                availableAtEnd,
                demandSignals,
                reservationsCount,
                directRidesCount,
                hotspot,
                balanceStatus);
    }

    private DemandThresholds readThresholds(Map<String, AttributeValue> item) {
        int hotspotMaxAvailable = readInt(item, "hotspotMaxAvailable", DemandThresholds.DEFAULT_HOTSPOT_MAX_AVAILABLE);
        int hotspotMinSignals = readInt(item, "hotspotMinSignals", DemandThresholds.DEFAULT_HOTSPOT_MIN_SIGNALS);
        int surplusMinAvailable = readInt(item, "surplusMinAvailable", DemandThresholds.DEFAULT_SURPLUS_MIN_AVAILABLE);
        return new DemandThresholds(
                hotspotMaxAvailable,
                hotspotMinSignals,
                surplusMinAvailable,
                targetAvailableVehicles,
                surplusReserve);
    }

    private static ZoneId parseZoneId(String raw) {
        return switch (ZoneId.parse(raw)) {
            case ParseResult.Valid<ZoneId> valid -> valid.value();
            case ParseResult.Invalid<ZoneId> invalid ->
                    throw new IllegalStateException("Invalid zoneId in dm_demand: " + invalid.reason());
        };
    }

    private static VehicleType parseVehicleType(String raw) {
        return switch (VehicleType.parse(raw)) {
            case ParseResult.Valid<VehicleType> valid -> valid.value();
            case ParseResult.Invalid<VehicleType> invalid ->
                    throw new IllegalStateException("Invalid vehicleType in dm_demand: " + invalid.reason());
        };
    }

    private static String requiredString(Map<String, AttributeValue> item, String attributeName) {
        String value = optionalString(item, attributeName);
        if (value == null || value.isBlank())
            throw new IllegalStateException("Missing required attribute in dm_demand item: " + attributeName);
        return value;
    }

    private static String optionalString(Map<String, AttributeValue> item, String attributeName) {
        AttributeValue attribute = item.get(attributeName);
        return attribute == null ? null : attribute.s();
    }

    private static int readInt(Map<String, AttributeValue> item, String attributeName, int fallback) {
        AttributeValue attribute = item.get(attributeName);
        if (attribute == null || attribute.n() == null || attribute.n().isBlank())
            return fallback;
        return Integer.parseInt(attribute.n());
    }

    private static boolean readBoolean(Map<String, AttributeValue> item, String attributeName) {
        AttributeValue attribute = item.get(attributeName);
        return attribute != null && Boolean.TRUE.equals(attribute.bool());
    }

    private static Instant readInstant(Map<String, AttributeValue> item, String attributeName, Instant fallback) {
        String raw = optionalString(item, attributeName);
        if (raw == null || raw.isBlank())
            return fallback;
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException parseException) {
            return fallback;
        }
    }
}
