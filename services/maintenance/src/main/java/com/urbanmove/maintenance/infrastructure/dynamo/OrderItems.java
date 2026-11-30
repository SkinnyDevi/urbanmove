package com.urbanmove.maintenance.infrastructure.dynamo;

import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.instant;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.optional;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.putIfPresent;
import static com.urbanmove.maintenance.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_PK;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.GSI1_SK;
import static com.urbanmove.maintenance.infrastructure.dynamo.MaintenanceTable.PK;

import com.urbanmove.maintenance.domain.Identifiers.MaintenanceOrderId;
import com.urbanmove.maintenance.domain.Identifiers.TechnicianId;
import com.urbanmove.maintenance.domain.Identifiers.VehicleId;
import com.urbanmove.maintenance.domain.Identifiers.ZoneId;
import com.urbanmove.maintenance.domain.MaintenanceOrder;
import com.urbanmove.maintenance.domain.MaintenanceOrderStatus;
import com.urbanmove.maintenance.domain.MaintenanceReason;
import com.urbanmove.maintenance.domain.MaintenanceWork;
import com.urbanmove.maintenance.domain.VehicleType;
import com.urbanmove.maintenance.infrastructure.events.EventEnvelopes;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción entre una orden de mantenimiento y su item de DynamoDB (índice gsi1 por estado y fecha). */
final class OrderItems {
    private OrderItems() {
    }

    static String statusPartition(MaintenanceOrderStatus status) {
        return "STATUS#" + status.name();
    }

    static String sortKey(MaintenanceOrder.Snapshot order) {
        return EventEnvelopes.timestamp(order.createdAt()) + "#" + order.orderId().value();
    }

    static Map<String, AttributeValue> toItem(MaintenanceOrder.Snapshot o, long version) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(MaintenanceTable.orderKey(o.orderId().value())));
        item.put(GSI1_PK, s(statusPartition(o.status())));
        item.put(GSI1_SK, s(sortKey(o)));
        item.put("orderId", s(o.orderId().value()));
        item.put("vehicleId", s(o.vehicleId().value()));
        item.put("vehicleType", s(o.vehicleType().name()));
        item.put("reason", s(o.reason().name()));
        item.put("zoneId", s(o.zoneId().value()));
        item.put("status", s(o.status().name()));
        item.put("workPerformed", AttributeValue.fromL(o.workPerformed().stream().sorted().map(w -> s(w.name())).toList()));
        item.put("createdAt", s(o.createdAt().toString()));
        item.put("rowVersion", n(version));
        putIfPresent(item, "technicianId", o.technicianId() == null ? null : o.technicianId().value());
        putIfPresent(item, "notes", o.notes());
        putIfPresent(item, "triggeredByEventId", o.triggeredByEventId());
        putIfPresent(item, "withdrawnAt", o.withdrawnAt());
        putIfPresent(item, "returnedAt", o.returnedAt());
        putIfPresent(item, "returnZoneId", o.returnZoneId() == null ? null : o.returnZoneId().value());
        putIfPresent(item, "cancellationReason", o.cancellationReason());
        return item;
    }

    static MaintenanceOrder toOrder(Map<String, AttributeValue> item) {
        Set<MaintenanceWork> work = EnumSet.noneOf(MaintenanceWork.class);
        if (item.containsKey("workPerformed")) {
            item.get("workPerformed").l().forEach(w -> work.add(MaintenanceWork.valueOf(w.s())));
        }
        String technician = optional(item, "technicianId");
        String trigger = optional(item, "triggeredByEventId");
        String returnZone = optional(item, "returnZoneId");
        return MaintenanceOrder.rehydrate(new MaintenanceOrder.Snapshot(
                new MaintenanceOrderId(item.get("orderId").s()),
                new VehicleId(item.get("vehicleId").s()),
                VehicleType.valueOf(item.get("vehicleType").s()),
                MaintenanceReason.valueOf(item.get("reason").s()),
                new ZoneId(item.get("zoneId").s()),
                MaintenanceOrderStatus.valueOf(item.get("status").s()),
                technician == null ? null : new TechnicianId(technician),
                work,
                optional(item, "notes"),
                trigger == null ? null : UUID.fromString(trigger),
                Instant.parse(item.get("createdAt").s()),
                instant(item, "withdrawnAt"),
                instant(item, "returnedAt"),
                returnZone == null ? null : new ZoneId(returnZone),
                optional(item, "cancellationReason"),
                Long.parseLong(item.get("rowVersion").n())));
    }
}
