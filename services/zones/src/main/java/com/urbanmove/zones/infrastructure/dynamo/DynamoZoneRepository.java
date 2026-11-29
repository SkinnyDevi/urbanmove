package com.urbanmove.zones.infrastructure.dynamo;

import com.urbanmove.zones.domain.Zone;
import com.urbanmove.zones.domain.ZoneId;
import com.urbanmove.zones.domain.ZoneReader;
import com.urbanmove.zones.domain.ZoneWriter;
import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

/** Repositorio DynamoDB del catálogo de zonas; el catálogo es pequeño y se lee entero con un Scan paginado. */
public final class DynamoZoneRepository implements ZoneReader, ZoneWriter {
    private final DynamoDbClient dynamo;
    private final String table;
    private final Clock clock;

    public DynamoZoneRepository(DynamoDbClient dynamo, String table, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public List<Zone> findAll() {
        return dynamo.scanPaginator(r -> r.tableName(table).consistentRead(true)).items().stream()
                .map(ZoneItems::toZone)
                .sorted(Comparator.comparing(zone -> zone.id().value()))
                .toList();
    }

    @Override
    public Optional<Zone> findById(ZoneId id) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(Map.of(ZonesTable.PK, AttributeValue.fromS(ZonesTable.zoneKey(id.value()))))).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(ZoneItems.toZone(item));
    }

    @Override
    public int saveIfAbsent(Collection<Zone> zones) {
        int inserted = 0;
        for (Zone zone : zones) {
            try {
                dynamo.putItem(r -> r.tableName(table)
                        .item(ZoneItems.toItem(zone, clock.instant()))
                        .conditionExpression("attribute_not_exists(" + ZonesTable.PK + ")"));
                inserted++;
            } catch (ConditionalCheckFailedException alreadyThere) {
            }
        }
        return inserted;
    }
}
