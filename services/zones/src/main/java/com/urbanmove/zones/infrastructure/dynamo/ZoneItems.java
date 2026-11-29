package com.urbanmove.zones.infrastructure.dynamo;

import com.urbanmove.zones.domain.GeoPoint;
import com.urbanmove.zones.domain.Zone;
import com.urbanmove.zones.domain.ZoneId;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción entre una Zone y su item de DynamoDB. */
final class ZoneItems {
    private ZoneItems() {
    }

    static Map<String, AttributeValue> toItem(Zone zone, Instant createdAt) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(ZonesTable.PK, s(ZonesTable.zoneKey(zone.id().value())));
        item.put("zoneId", s(zone.id().value()));
        item.put("name", s(zone.name()));
        item.put("centerLat", n(zone.center().lat()));
        item.put("centerLon", n(zone.center().lon()));
        item.put("radiusMeters", n(zone.radiusMeters()));
        item.put("capacity", n(zone.capacity()));
        item.put("parkingRestrictions", AttributeValue.fromL(zone.parkingRestrictions().stream()
                .map(ZoneItems::s).toList()));
        item.put("createdAt", s(createdAt.toString()));
        return item;
    }

    static Zone toZone(Map<String, AttributeValue> item) {
        List<String> restrictions = item.get("parkingRestrictions").l().stream().map(AttributeValue::s).toList();
        return new Zone(
                new ZoneId(item.get("zoneId").s()),
                item.get("name").s(),
                new GeoPoint(Double.parseDouble(item.get("centerLat").n()), Double.parseDouble(item.get("centerLon").n())),
                Integer.parseInt(item.get("radiusMeters").n()),
                Integer.parseInt(item.get("capacity").n()),
                restrictions);
    }

    private static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue n(Number value) {
        return AttributeValue.fromN(value.toString());
    }
}
