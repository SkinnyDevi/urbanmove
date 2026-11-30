package com.urbanmove.availability.infrastructure.dynamo;

import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1_PK;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.GSI1_SK;
import static com.urbanmove.availability.infrastructure.dynamo.AvailabilityTable.PK;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.availability.infrastructure.dynamo.DynamoItems.s;

import com.urbanmove.availability.domain.VehicleAvailability;
import com.urbanmove.availability.domain.VehicleId;
import com.urbanmove.availability.domain.VehicleStatus;
import com.urbanmove.availability.domain.VehicleType;
import com.urbanmove.availability.domain.ZoneId;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción entre la disponibilidad de un vehículo y su item de DynamoDB (gsi1: estado / zona#tipo#vehículo). */
final class VehicleItems {
    private VehicleItems() {
    }

    static Map<String, AttributeValue> toItem(VehicleAvailability.Snapshot v, Instant updatedAt, long version) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AvailabilityTable.vehicleKey(v.vehicleId().value())));
        item.put(GSI1_PK, s(AvailabilityTable.statusKey(v.status().name())));
        item.put(GSI1_SK, s(AvailabilityTable.locationKey(v.zoneId().value(), v.vehicleType().name(), v.vehicleId().value())));
        item.put("vehicleId", s(v.vehicleId().value()));
        item.put("vehicleType", s(v.vehicleType().name()));
        item.put("zoneId", s(v.zoneId().value()));
        item.put("status", s(v.status().name()));
        item.put("batteryLow", AttributeValue.fromBool(v.batteryLow()));
        item.put("updatedAt", s(updatedAt.toString()));
        item.put("rowVersion", n(version));
        return item;
    }

    static VehicleAvailability toVehicle(Map<String, AttributeValue> item) {
        return VehicleAvailability.rehydrate(new VehicleAvailability.Snapshot(
                new VehicleId(item.get("vehicleId").s()),
                VehicleType.valueOf(item.get("vehicleType").s()),
                new ZoneId(item.get("zoneId").s()),
                VehicleStatus.valueOf(item.get("status").s()),
                item.containsKey("batteryLow") && item.get("batteryLow").bool(),
                Instant.parse(item.get("updatedAt").s()),
                Long.parseLong(item.get("rowVersion").n())));
    }
}
