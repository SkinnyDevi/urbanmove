package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Ordenación determinista de eventos trusted/ por (timestamp, prioridad causal, eventId).
 * Garantiza un orden causal consistente cuando varios eventos comparten el mismo segundo UTC.
 */
public final class EventOrdering {

    private static final Map<String, Integer> EVENT_PRIORITIES = Map.ofEntries(
            Map.entry("UserRegistered", 0),
            Map.entry("VehiclePurchased", 1),
            Map.entry("VehicleReserved", 2),
            Map.entry("ReservationCancelled", 3),
            Map.entry("ReservationExpired", 4),
            Map.entry("RideStarted", 5),
            Map.entry("RideFinished", 6),
            Map.entry("VehicleBatteryLow", 7),
            Map.entry("VehicleWithdrawnForMaintenance", 8),
            Map.entry("VehicleReturnedToService", 9),
            Map.entry("DemandHotspotDetected", 10),
            Map.entry("RelocationOrderCreated", 11),
            Map.entry("RelocationOrderCompleted", 12),
            Map.entry("VehicleRetired", 13));

    private static final int DEFAULT_PRIORITY = 99;

    public static final Comparator<TrustedEvent> COMPARATOR = Comparator
            .comparing(TrustedEvent::timestamp)
            .thenComparingInt(event -> priorityOf(event.eventType()))
            .thenComparing(TrustedEvent::eventId);

    private EventOrdering() {
    }

    public static int priorityOf(String eventType) {
        if (eventType == null) {
            return DEFAULT_PRIORITY;
        }

        return EVENT_PRIORITIES.getOrDefault(eventType, DEFAULT_PRIORITY);
    }

    public static List<TrustedEvent> sort(List<TrustedEvent> events) {
        if (events == null || events.isEmpty()) {
            return List.of();
        }
		
        return events.stream().sorted(COMPARATOR).toList();
    }
}
