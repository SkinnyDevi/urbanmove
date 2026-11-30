package com.urbanmove.availability.infrastructure.dynamo;

import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1_SK;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.key;

import com.urbanmove.availability.application.port.VehiclePage;
import com.urbanmove.availability.application.port.VehicleReader;
import com.urbanmove.availability.application.port.VehicleSearch;
import com.urbanmove.availability.application.port.ZoneSummary;
import com.urbanmove.availability.domain.VehicleAvailability;
import com.urbanmove.availability.domain.VehicleId;
import com.urbanmove.availability.domain.VehicleStatus;
import com.urbanmove.availability.domain.VehicleType;
import com.urbanmove.availability.domain.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto de lectura: un vehículo, la búsqueda paginada y el resumen por zona. */
public final class DynamoVehicleReader implements VehicleReader {
    private final DynamoDbClient dynamo;
    private final String table;
    private final StatusIndexQuery index;

    public DynamoVehicleReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo);
        this.table = Objects.requireNonNull(table);
        this.index = new StatusIndexQuery(dynamo, table);
    }

    @Override
    public Optional<VehicleAvailability> findById(VehicleId id) {
        Map<String, AttributeValue> item = dynamo.getItem(r -> r.tableName(table).consistentRead(true)
                .key(key(AvailabilityTable.vehicleKey(id.value())))).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(VehicleItems.toVehicle(item));
    }

    @Override
    public VehiclePage search(VehicleSearch search) {
        String after = VehicleCursor.decode(search.cursor());
        List<Map<String, AttributeValue>> items = index.run(search.status(), search.zoneId(), search.vehicleType(),
                after, search.limit() + 1);
        boolean more = items.size() > search.limit();
        List<Map<String, AttributeValue>> page = more ? items.subList(0, search.limit()) : items;
        String next = more ? VehicleCursor.encode(page.get(page.size() - 1).get(GSI1_SK).s()) : null;
        return new VehiclePage(page.stream().map(VehicleItems::toVehicle).toList(), next);
    }

    @Override
    public List<ZoneSummary> summary(ZoneId zoneId, VehicleType vehicleType) {
        Map<String, Map<VehicleStatus, Integer>> counts = new TreeMap<>();
        for (VehicleStatus status : VehicleStatus.values()) {
            for (Map<String, AttributeValue> item : index.run(status, zoneId, vehicleType, null, Integer.MAX_VALUE)) {
                String key = item.get("zoneId").s() + "#" + item.get("vehicleType").s();
                counts.computeIfAbsent(key, k -> new EnumMap<>(VehicleStatus.class)).merge(status, 1, Integer::sum);
            }
        }
        List<ZoneSummary> result = new ArrayList<>();
        counts.forEach((key, byStatus) -> {
            String[] parts = key.split("#");
            result.add(new ZoneSummary(new ZoneId(parts[0]), VehicleType.valueOf(parts[1]), byStatus));
        });
        return result;
    }
}
