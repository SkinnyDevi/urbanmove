package com.urbanmove.analytics.infrastructure.out.persistence;

import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems.s;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_NAME;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.PK;

import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.demand.DemandThresholds;
import com.urbanmove.analytics.architecture.model.demand.DemandView;
import com.urbanmove.analytics.architecture.ports.out.persistence.DemandMartReader;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

/** Adaptador DynamoDB del puerto `DemandMartReader` sobre `urbanmove-analytics`. */
public final class DynamoDemandMartReader implements DemandMartReader {

    private static final String PK_PREFIX = "DM_DEMAND#HOUR#";
    private static final String HOTSPOTS_PK_PREFIX = "DM_DEMAND#HOTSPOTS#";

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoDemandMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public DemandView findDemand(
            DemandGrain grain,
            ZoneId zoneId,
            VehicleType vehicleType,
            InstantRange range,
            boolean onlyHotspots) {
        List<Map<String, AttributeValue>> rawItems = loadItems(range, onlyHotspots);
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, clock.instant()).orElse(clock.instant());

        List<DemandSlot> slots = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            if (AnalyticsItems.demandGrainFromItem(item) != grain) {
                continue;
            }
            DemandSlot slot = AnalyticsItems.demandSlotFromItem(item);
            if (zoneId != null && !zoneId.equals(slot.zoneId())) {
                continue;
            }
            if (vehicleType != null && !vehicleType.equals(slot.vehicleType())) {
                continue;
            }
            if (onlyHotspots && !slot.hotspot()) {
                continue;
            }
            if (!withinRange(slot.timeSlot().start(), range)) {
                continue;
            }
            slots.add(slot);
        }

        slots.sort(Comparator
                .comparing((DemandSlot s) -> s.timeSlot().start())
                .thenComparing(s -> s.zoneId().value())
                .thenComparing(s -> s.vehicleType() == null ? "" : s.vehicleType().name()));

        return new DemandView(grain, generatedAt, DemandThresholds.DEFAULT, slots);
    }

    private List<Map<String, AttributeValue>> loadItems(InstantRange range, boolean onlyHotspots) {
        if (range != null && range.start() != null && range.end() != null) {
            Instant hour = range.start().truncatedTo(ChronoUnit.HOURS);
            Instant endHour = range.end().truncatedTo(ChronoUnit.HOURS);
            List<Map<String, AttributeValue>> collected = new ArrayList<>();
            while (!hour.isAfter(endHour)) {
                if (onlyHotspots) {
                    collected.addAll(queryHotspotsByHour(hour));
                } else {
                    collected.addAll(AnalyticsItems.queryByPk(dynamo, tableName, PK_PREFIX + hour));
                }
                hour = hour.plus(1, ChronoUnit.HOURS);
            }
            return collected;
        }
        return scanDemandItems();
    }

    private List<Map<String, AttributeValue>> queryHotspotsByHour(Instant hourStart) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryRequest.Builder request = QueryRequest.builder()
                    .tableName(tableName)
                    .indexName(GSI1_NAME)
                    .keyConditionExpression("#gpk = :gpk")
                    .expressionAttributeNames(Map.of("#gpk", GSI1_PK))
                    .expressionAttributeValues(Map.of(":gpk", s(HOTSPOTS_PK_PREFIX + hourStart)));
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

    private List<Map<String, AttributeValue>> scanDemandItems() {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanRequest.Builder request = ScanRequest.builder()
                    .tableName(tableName)
                    .filterExpression("begins_with(#pk, :prefix)")
                    .expressionAttributeNames(Map.of("#pk", PK))
                    .expressionAttributeValues(Map.of(":prefix", s(PK_PREFIX)));
            if (startKey != null) {
                request.exclusiveStartKey(startKey);
            }
            ScanResponse response = dynamo.scan(request.build());
            items.addAll(response.items());
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
        return items;
    }

    private static boolean withinRange(Instant instant, InstantRange range) {
        if (range == null) {
            return true;
        }
        if (range.start() != null && instant.isBefore(range.start())) {
            return false;
        }
        if (range.end() != null && instant.isAfter(range.end())) {
            return false;
        }
        return true;
    }
}
