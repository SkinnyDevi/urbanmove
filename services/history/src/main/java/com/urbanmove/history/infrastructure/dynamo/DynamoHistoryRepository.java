package com.urbanmove.history.infrastructure.dynamo;

import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_CORRELATION;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_CORRELATION_PK;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_EVENT_TYPE;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_EVENT_TYPE_PK;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_ZONE;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.GSI_ZONE_PK;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.PK;
import static com.urbanmove.history.infrastructure.dynamo.HistoryTable.SK;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import com.urbanmove.history.application.DuplicateEventException;
import com.urbanmove.history.application.port.HistoryEventReader;
import com.urbanmove.history.application.port.HistoryEventWriter;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.application.port.ProcessedEvents;
import com.urbanmove.history.domain.HistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneRef;

/** Adaptador DynamoDB de history: proyección atómica idempotente y consultas por índice. */
public final class DynamoHistoryRepository implements HistoryEventReader, HistoryEventWriter, ProcessedEvents {
    private static final String CONDITIONAL_CHECK_FAILED = "ConditionalCheckFailed";
    private static final Pattern SK_PATTERN =
            Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{9}Z#[0-9a-fA-F-]+$");

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoHistoryRepository(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
    }

    @Override
    public boolean isProcessed(UUID eventId) {
        Map<String, AttributeValue> item = dynamo.getItem(request -> request.tableName(table).consistentRead(true)
                .key(Map.of(
                        PK, stringAttr(HistoryTable.processedPk(eventId)),
                        SK, stringAttr(HistoryTable.processedSk()))))
                .item();

        return item != null && !item.isEmpty();
    }

    @Override
    public void record(HistoryEvent event) {
        String sortKey = HistoryTable.eventSk(event.timestamp(), event.eventId());
        List<TransactWriteItem> items = buildTransactionItems(event, sortKey);

        try {
            dynamo.transactWriteItems(request -> request.transactItems(items));
        } catch (TransactionCanceledException exception) {
            List<CancellationReason> reasons = exception.cancellationReasons();
            if (reasons != null && !reasons.isEmpty()
                    && CONDITIONAL_CHECK_FAILED.equals(reasons.get(0).code()))
                throw new DuplicateEventException(event.eventId());

            throw exception;
        }
    }

    private List<TransactWriteItem> buildTransactionItems(HistoryEvent event, String sortKey) {
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(buildProcessedTransactionItem(event));
        items.add(putItem(toGlobalItem(event, sortKey)));

        Set<VehicleId> distinctVehicles = new LinkedHashSet<>(event.indexedVehicleIds());
        for (VehicleId vehicleId : distinctVehicles)
            items.add(putItem(toTimelineItem(HistoryTable.vehiclePk(vehicleId), sortKey, event)));

        if (event.userId() != null)
            items.add(putItem(toTimelineItem(HistoryTable.userPk(event.userId()), sortKey, event)));

        return items;
    }

    private TransactWriteItem buildProcessedTransactionItem(HistoryEvent event) {
        Map<String, AttributeValue> processed = new HashMap<>();
        processed.put(PK, stringAttr(HistoryTable.processedPk(event.eventId())));
        processed.put(SK, stringAttr(HistoryTable.processedSk()));
        processed.put("eventId", stringAttr(event.eventId().toString()));
        processed.put("eventType", stringAttr(event.eventType().name()));
        processed.put("correlationId", stringAttr(event.correlationId().toString()));
        processed.put("recordedAt", stringAttr(event.recordedAt().toString()));
        return TransactWriteItem.builder().put(put -> put
                .tableName(table)
                .item(processed)
                .conditionExpression("attribute_not_exists(#pk)")
                .expressionAttributeNames(Map.of("#pk", PK)))
                .build();
    }

    @Override
    public boolean existsForVehicle(VehicleId vehicleId) {
        return existsForPartition(HistoryTable.vehiclePk(vehicleId));
    }

    @Override
    public boolean existsForUser(UserId userId) {
        return existsForPartition(HistoryTable.userPk(userId));
    }

    @Override
    public HistoryPage search(HistoryQuery query) {
        PartitionTarget target = selectPartition(query);
        return executeQuery(target, query);
    }

    @Override
    public HistoryPage searchByVehicle(VehicleId vehicleId, HistoryQuery query) {
        PartitionTarget target = PartitionTarget.main(
                HistoryTable.vehiclePk(vehicleId),
                query.userId() != null,
                false,
                query.zoneId() != null,
                query.eventType() != null,
                query.correlationId() != null);
        return executeQuery(target, query);
    }

    @Override
    public HistoryPage searchByUser(UserId userId, HistoryQuery query) {
        PartitionTarget target = PartitionTarget.main(
                HistoryTable.userPk(userId),
                false,
                query.vehicleId() != null,
                query.zoneId() != null,
                query.eventType() != null,
                query.correlationId() != null);
        return executeQuery(target, query);
    }

    private boolean existsForPartition(String partitionKey) {
        QueryResponse response = dynamo.query(request -> request
                .tableName(table)
                .consistentRead(true)
                .keyConditionExpression("#pk = :pk")
                .expressionAttributeNames(Map.of("#pk", PK))
                .expressionAttributeValues(Map.of(":pk", stringAttr(partitionKey)))
                .projectionExpression("#pk")
                .limit(1));
        return response.hasItems() && !response.items().isEmpty();
    }

    private static PartitionTarget selectPartition(HistoryQuery query) {
        if (query.vehicleId() != null) 
            return PartitionTarget.main(
                    HistoryTable.vehiclePk(query.vehicleId()),
                    query.userId() != null,
                    false,
                    query.zoneId() != null,
                    query.eventType() != null,
                    query.correlationId() != null);
        
        if (query.userId() != null) 
            return PartitionTarget.main(
                    HistoryTable.userPk(query.userId()),
                    false,
                    false,
                    query.zoneId() != null,
                    query.eventType() != null,
                    query.correlationId() != null);
        
        if (query.correlationId() != null) 
            return PartitionTarget.gsi(
                    GSI_CORRELATION,
                    GSI_CORRELATION_PK,
                    query.correlationId().toString(),
                    false,
                    false,
                    query.zoneId() != null,
                    query.eventType() != null,
                    false);
        
        if (query.zoneId() != null) 
            return PartitionTarget.gsi(
                    GSI_ZONE,
                    GSI_ZONE_PK,
                    query.zoneId().value(),
                    false,
                    false,
                    false,
                    query.eventType() != null,
                    false);
        
        if (query.eventType() != null) 
            return PartitionTarget.gsi(
                    GSI_EVENT_TYPE,
                    GSI_EVENT_TYPE_PK,
                    query.eventType().name(),
                    false,
                    false,
                    false,
                    false,
                    false);
        
        return PartitionTarget.main(HistoryTable.eventsPk(), false, false, false, false, false);
    }

    private HistoryPage executeQuery(PartitionTarget target, HistoryQuery query) {
        Map<String, String> names = new HashMap<>();
        Map<String, AttributeValue> values = new HashMap<>();
        String keyCondition = buildKeyCondition(target, query, names, values);
        String filterExpression = buildFilterExpression(target, query, names, values);
        Map<String, AttributeValue> exclusiveStartKey = decodeCursor(query.cursor(), target);
        List<Map<String, AttributeValue>> collected = fetchPageItems(
                target, keyCondition, filterExpression, names, values, exclusiveStartKey, query.limit() + 1);

        boolean hasMore = collected.size() > query.limit();
        List<Map<String, AttributeValue>> pageItems = hasMore ? collected.subList(0, query.limit()) : collected;
        String nextCursor = hasMore ? encodeCursor(pageItems.get(pageItems.size() - 1), target) : null;
        return new HistoryPage(pageItems.stream().map(DynamoHistoryRepository::toHistoryEvent).toList(), nextCursor);
    }

    private static String buildKeyCondition(
            PartitionTarget target,
            HistoryQuery query,
            Map<String, String> names,
            Map<String, AttributeValue> values) {
        names.put("#pk", target.partitionAttr());
        values.put(":pk", stringAttr(target.partitionValue()));
        StringBuilder keyCondition = new StringBuilder("#pk = :pk");

        if (query.from() != null && query.to() != null) {
            names.put("#sk", SK);
            values.put(":from", stringAttr(HistoryTable.fromSk(query.from())));
            values.put(":to", stringAttr(HistoryTable.toSk(query.to())));
            keyCondition.append(" AND #sk BETWEEN :from AND :to");
        } else if (query.from() != null) {
            names.put("#sk", SK);
            values.put(":from", stringAttr(HistoryTable.fromSk(query.from())));
            keyCondition.append(" AND #sk >= :from");
        } else if (query.to() != null) {
            names.put("#sk", SK);
            values.put(":to", stringAttr(HistoryTable.toSk(query.to())));
            keyCondition.append(" AND #sk <= :to");
        }

        return keyCondition.toString();
    }

    private static String buildFilterExpression(
            PartitionTarget target,
            HistoryQuery query,
            Map<String, String> names,
            Map<String, AttributeValue> values) {
        List<String> filters = new ArrayList<>();
        if (target.filterUser())
            addFilter("userId", query.userId().value(), names, values, filters);
        if (target.filterVehicle())
            addFilter("vehicleId", query.vehicleId().value(), names, values, filters);
        if (target.filterZone())
            addFilter("zoneId", query.zoneId().value(), names, values, filters);
        if (target.filterEventType())
            addFilter("eventType", query.eventType().name(), names, values, filters);
        if (target.filterCorrelation())
            addFilter("correlationId", query.correlationId().toString(), names, values, filters);

        return filters.isEmpty() ? null : String.join(" AND ", filters);
    }

    private static void addFilter(
            String attributeName,
            String attributeValue,
            Map<String, String> names,
            Map<String, AttributeValue> values,
            List<String> filters) {
        String namePlaceholder = "#" + attributeName;
        String valuePlaceholder = ":" + attributeName;
        names.put(namePlaceholder, attributeName);
        values.put(valuePlaceholder, stringAttr(attributeValue));
        filters.add(namePlaceholder + " = " + valuePlaceholder);
    }

    private List<Map<String, AttributeValue>> fetchPageItems(
            PartitionTarget target,
            String keyCondition,
            String filterExpression,
            Map<String, String> names,
            Map<String, AttributeValue> values,
            Map<String, AttributeValue> exclusiveStartKey,
            int wantedCount) {
        List<Map<String, AttributeValue>> collected = new ArrayList<>();
        Map<String, AttributeValue> nextStartKey = exclusiveStartKey;

        do {
            int remaining = wantedCount - collected.size();
            int batchLimit = filterExpression == null ? remaining : Math.min(Math.max(remaining * 2, 50), 500);
            QueryRequest.Builder request = QueryRequest.builder()
                    .tableName(table)
                    .keyConditionExpression(keyCondition)
                    .expressionAttributeNames(names)
                    .expressionAttributeValues(values)
                    .scanIndexForward(false)
                    .limit(batchLimit);

            if (target.indexName() != null)
                request.indexName(target.indexName());
            else
                request.consistentRead(true);

            if (filterExpression != null)
                request.filterExpression(filterExpression);

            if (nextStartKey != null)
                request.exclusiveStartKey(nextStartKey);

            QueryResponse response = dynamo.query(request.build());
            collected.addAll(response.items());
            nextStartKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (nextStartKey != null && collected.size() < wantedCount);

        return collected;
    }

    private static String encodeCursor(Map<String, AttributeValue> item, PartitionTarget target) {
        String pk = item.get(PK).s();
        String sk = item.get(SK).s();
        String raw = target.indexName() == null
                ? "v1|" + pk + "|" + sk
                : "v1|" + pk + "|" + sk + "|" + target.partitionAttr() + "|" + item.get(target.partitionAttr()).s();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, AttributeValue> decodeCursor(String cursor, PartitionTarget target) {
        if (cursor == null || cursor.isBlank())
            return null;

        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", -1);
            if (!"v1".equals(parts[0]))
                throw new IllegalArgumentException("Invalid cursor version");
            
            if (target.indexName() == null) {
                if (parts.length != 3 || !target.partitionValue().equals(parts[1])
                        || !SK_PATTERN.matcher(parts[2]).matches())
                    throw new IllegalArgumentException("Invalid cursor");

                return Map.of(PK, stringAttr(parts[1]), SK, stringAttr(parts[2]));
            }

            if (parts.length != 5
                    || parts[1].isEmpty()
                    || !SK_PATTERN.matcher(parts[2]).matches()
                    || !target.partitionAttr().equals(parts[3])
                    || !target.partitionValue().equals(parts[4]))
                throw new IllegalArgumentException("Invalid cursor");

            return Map.of(
                    PK, stringAttr(parts[1]),
                    SK, stringAttr(parts[2]),
                    parts[3], stringAttr(parts[4]));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid cursor", exception);
        }
    }

    private TransactWriteItem putItem(Map<String, AttributeValue> item) {
        return TransactWriteItem.builder().put(put -> put.tableName(table).item(item)).build();
    }

    private static Map<String, AttributeValue> toGlobalItem(HistoryEvent event, String sortKey) {
        Map<String, AttributeValue> item = toTimelineItem(HistoryTable.eventsPk(), sortKey, event);
        item.put(GSI_CORRELATION_PK, stringAttr(event.correlationId().toString()));
        item.put(GSI_EVENT_TYPE_PK, stringAttr(event.eventType().name()));
        if (event.zoneRef().isPresent())
            item.put(GSI_ZONE_PK, stringAttr(event.zoneRef().asNullableValue()));

        return item;
    }

    private static Map<String, AttributeValue> toTimelineItem(String partitionKey, String sortKey, HistoryEvent event) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, stringAttr(partitionKey));
        item.put(SK, stringAttr(sortKey));
        item.put("eventId", stringAttr(event.eventId().toString()));
        item.put("timestamp", stringAttr(event.timestamp().toString()));
        item.put("source", stringAttr(event.source()));
        item.put("eventType", stringAttr(event.eventType().name()));
        item.put("schemaVersion", stringAttr(event.schemaVersion()));
        item.put("correlationId", stringAttr(event.correlationId().toString()));
        item.put("recordedAt", stringAttr(event.recordedAt().toString()));
        item.put("payloadJson", stringAttr(event.payloadJson()));
        item.put("indexedVehicleIds", AttributeValue.fromL(
                event.indexedVehicleIds().stream().map(vehicle -> stringAttr(vehicle.value())).toList()));

        if (event.vehicleId() != null)
            item.put("vehicleId", stringAttr(event.vehicleId().value()));

        if (event.userId() != null)
            item.put("userId", stringAttr(event.userId().value()));

        if (event.zoneRef().isPresent())
            item.put("zoneId", stringAttr(event.zoneRef().asNullableValue()));

        return item;
    }

    private static HistoryEvent toHistoryEvent(Map<String, AttributeValue> item) {
        List<VehicleId> indexed = item.containsKey("indexedVehicleIds")
                ? item.get("indexedVehicleIds").l().stream().map(attr -> new VehicleId(attr.s())).toList()
                : List.of();
        VehicleId vehicleId = item.containsKey("vehicleId") ? new VehicleId(item.get("vehicleId").s()) : null;
        UserId userId = item.containsKey("userId") ? new UserId(item.get("userId").s()) : null;
        ZoneRef zoneRef = item.containsKey("zoneId") ? ZoneRef.ofNullable(item.get("zoneId").s()) : ZoneRef.NONE;

        return new HistoryEvent(
                UUID.fromString(item.get("eventId").s()),
                Instant.parse(item.get("timestamp").s()),
                item.get("source").s(),
                HistoryEventType.valueOf(item.get("eventType").s()),
                item.get("schemaVersion").s(),
                UUID.fromString(item.get("correlationId").s()),
                vehicleId,
                indexed,
                userId,
                zoneRef,
                Instant.parse(item.get("recordedAt").s()),
                item.get("payloadJson").s());
    }

    private static AttributeValue stringAttr(String value) {
        return AttributeValue.fromS(value);
    }

    private record PartitionTarget(
            String indexName,
            String partitionAttr,
            String partitionValue,
            boolean filterUser,
            boolean filterVehicle,
            boolean filterZone,
            boolean filterEventType,
            boolean filterCorrelation) {

        static PartitionTarget main(String pkValue, boolean filterUser, boolean filterVehicle,
                                    boolean filterZone, boolean filterEventType, boolean filterCorrelation) {
            return new PartitionTarget(null, PK, pkValue, filterUser, filterVehicle, filterZone,
                    filterEventType, filterCorrelation);
        }

        static PartitionTarget gsi(String indexName, String partitionAttr, String partitionValue,
                                   boolean filterUser, boolean filterVehicle, boolean filterZone,
                                   boolean filterEventType, boolean filterCorrelation) {
            return new PartitionTarget(indexName, partitionAttr, partitionValue, filterUser, filterVehicle,
                    filterZone, filterEventType, filterCorrelation);
        }
    }
}
