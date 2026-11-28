package com.urbanmove.telemetry.infrastructure.dynamo;

import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.telemetry.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_PK;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.GSI1_SK;
import static com.urbanmove.telemetry.infrastructure.dynamo.TelemetryTable.PK;

import com.urbanmove.telemetry.domain.BatteryAlert;
import com.urbanmove.telemetry.domain.Location;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import com.urbanmove.telemetry.domain.VehicleType;
import com.urbanmove.telemetry.domain.ZoneId;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Conversión entre la telemetría de un vehículo y su elemento de DynamoDB. */
final class TelemetryItems {
    static final int NO_READING = 999;

    private TelemetryItems() {
    }

    static String sortKey(Integer batteryLevel, VehicleId id) {
        return String.format("%03d", batteryLevel == null ? NO_READING : batteryLevel) + "#" + id.value();
    }

    static Map<String, AttributeValue> toItem(VehicleTelemetry vehicle, long version) {
        VehicleTelemetry.Snapshot v = vehicle.snapshot();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(TelemetryTable.vehicleKey(v.vehicleId().value())));
        item.put(GSI1_PK, s(TelemetryTable.zoneKey(v.zoneId().value())));
        item.put(GSI1_SK, s(sortKey(v.batteryLevel(), v.vehicleId())));
        item.put("vehicleId", s(v.vehicleId().value()));
        item.put("vehicleType", s(v.vehicleType().name()));
        item.put("zoneId", s(v.zoneId().value()));
        item.put("odometerKm", decimal(v.odometerKm()));
        item.put("odometerAtService", decimal(v.odometerAtService()));
        item.put("ridesSinceService", n(v.ridesSinceService()));
        item.put("batteryAlert", s(v.batteryAlert().name()));
        item.put("rowVersion", n(version));
        if (v.batteryLevel() != null) {
            item.put("batteryLevel", n(v.batteryLevel()));
        }
        if (v.location() != null) {
            item.put("lat", decimal(v.location().lat()));
            item.put("lon", decimal(v.location().lon()));
        }
        putIfPresent(item, "lastReadingAt", v.lastReadingAt());
        putIfPresent(item, "lastServiceAt", v.lastServiceAt());
        return item;
    }

    static VehicleTelemetry toTelemetry(Map<String, AttributeValue> item) {
        AttributeValue battery = item.get("batteryLevel");
        AttributeValue lat = item.get("lat");
        return VehicleTelemetry.rehydrate(new VehicleTelemetry.Snapshot(
                new VehicleId(item.get("vehicleId").s()),
                VehicleType.valueOf(item.get("vehicleType").s()),
                new ZoneId(item.get("zoneId").s()),
                battery == null ? null : Integer.parseInt(battery.n()),
                lat == null ? null : new Location(Double.parseDouble(lat.n()), Double.parseDouble(item.get("lon").n())),
                Double.parseDouble(item.get("odometerKm").n()),
                Double.parseDouble(item.get("odometerAtService").n()),
                Integer.parseInt(item.get("ridesSinceService").n()),
                BatteryAlert.valueOf(item.get("batteryAlert").s()),
                instant(item, "lastReadingAt"),
                instant(item, "lastServiceAt"),
                Long.parseLong(item.get("rowVersion").n())));
    }

    private static AttributeValue decimal(double value) {
        return AttributeValue.fromN(Double.toString(value));
    }

    private static void putIfPresent(Map<String, AttributeValue> item, String name, Instant value) {
        if (value != null) {
            item.put(name, s(value.toString()));
        }
    }

    private static Instant instant(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? null : Function.<String>identity().andThen(Instant::parse).apply(value.s());
    }
}
