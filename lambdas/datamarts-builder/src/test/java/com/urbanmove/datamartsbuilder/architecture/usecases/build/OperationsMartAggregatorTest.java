package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart.OperationsMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class OperationsMartAggregatorTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void handlesZeroCompletedOrdersAndOrphanCompletionsWithFallbackStrategy() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                TestEvents.relocationCreated(
                        "o1", "2026-11-09T08:00:00Z", "rel-pending", "zone-a", "zone-b", "BIKE", 4, "PREDICTIVE_MODEL"),
                // Orphan completion (no Created event in batch or state) -> defaults to THRESHOLD_RULE, createdCount=0
                TestEvents.relocationCompleted(
                        "o2", "2026-11-09T09:00:00Z", "rel-orphan", "zone-c", "zone-a", "SCOOTER",
                        List.of("veh-1", "veh-2"), "2026-11-09T08:30:00Z", "2026-11-09T09:00:00Z", 120)));

        List<OperationsMart> marts = new OperationsMartAggregator()
                .aggregate(events, new HashMap<>(), GENERATED);

        assertEquals(4, marts.size());
        OperationsMetrics pendingRoute = metric(marts, PeriodKey.all(), "zone-a", "zone-b", VehicleType.BIKE, RelocationStrategy.PREDICTIVE_MODEL);
        assertEquals(1, pendingRoute.ordersCreatedCount());
        assertEquals(0, pendingRoute.ordersCompletedCount());
        assertEquals(1, pendingRoute.ordersPendingCount());
        assertEquals(0.0, pendingRoute.completionRate());
        assertEquals(4, pendingRoute.plannedVehiclesCount());
        assertEquals(0, pendingRoute.movedVehiclesCount());
        assertEquals(0.0, pendingRoute.avgExecutionSeconds());
        assertEquals(0.0, pendingRoute.avgDelaySeconds());
        assertEquals(0.0, pendingRoute.onTimeRate());

        OperationsMetrics orphanRoute = metric(marts, PeriodKey.all(), "zone-c", "zone-a", VehicleType.SCOOTER, RelocationStrategy.THRESHOLD_RULE);
        assertEquals(0, orphanRoute.ordersCreatedCount());
        assertEquals(1, orphanRoute.ordersCompletedCount());
        assertEquals(0, orphanRoute.ordersPendingCount());
        assertEquals(0.0, orphanRoute.completionRate());
        assertEquals(2, orphanRoute.movedVehiclesCount());
        assertEquals(1800L, orphanRoute.totalExecutionSeconds());
        assertEquals(120L, orphanRoute.totalDelaySeconds());
        assertEquals(0, orphanRoute.onTimeOrdersCount());
        assertEquals(0.0, orphanRoute.onTimeRate());
    }

    @Test
    void joinsPreSeededAndInBatchOrdersAndComputesOnTimeAndDelayAverages() {
        Map<String, RelocationOrderRecord> orderState = new HashMap<>();
        orderState.put("rel-pre", new RelocationOrderRecord(
                "rel-pre",
                new ZoneId("zone-a"),
                new ZoneId("zone-b"),
                VehicleType.BIKE,
                RelocationStrategy.PREDICTIVE_MODEL,
                3,
                Instant.parse("2026-11-09T07:00:00Z"),
                null));

        List<TrustedEvent> events = EventOrdering.sort(List.of(
                TestEvents.relocationCompleted(
                        "e1", "2026-11-09T08:00:00Z", "rel-pre", "zone-a", "zone-b", "BIKE",
                        List.of("veh-1", "veh-2", "veh-3"), "2026-11-09T07:00:00Z", "2026-11-09T08:00:00Z", 0),
                TestEvents.relocationCreated(
                        "e2", "2026-11-09T08:10:00Z", "rel-new", "zone-a", "zone-b", "BIKE", 2, "PREDICTIVE_MODEL"),
                TestEvents.relocationCompleted(
                        "e3", "2026-11-09T08:40:00Z", "rel-new", "zone-a", "zone-b", "BIKE",
                        List.of("veh-4"), "2026-11-09T08:10:00Z", "2026-11-09T08:40:00Z", 300)));

        List<OperationsMart> marts = new OperationsMartAggregator().aggregate(events, orderState, GENERATED);
        OperationsMetrics dayMetrics = metric(
                marts,
                new PeriodKey(PeriodType.DAY, "2026-11-09"),
                "zone-a",
                "zone-b",
                VehicleType.BIKE,
                RelocationStrategy.PREDICTIVE_MODEL);

        assertEquals(1, dayMetrics.ordersCreatedCount());
        assertEquals(2, dayMetrics.ordersCompletedCount());
        assertEquals(0, dayMetrics.ordersPendingCount());
        assertEquals(1.0, dayMetrics.completionRate());
        assertEquals(2, dayMetrics.plannedVehiclesCount());
        assertEquals(4, dayMetrics.movedVehiclesCount());
        assertEquals(5400L, dayMetrics.totalExecutionSeconds());
        assertEquals(2700.0, dayMetrics.avgExecutionSeconds());
        assertEquals(300L, dayMetrics.totalDelaySeconds());
        assertEquals(150.0, dayMetrics.avgDelaySeconds());
        assertEquals(1, dayMetrics.onTimeOrdersCount());
        assertEquals(0.5, dayMetrics.onTimeRate());
    }

    private static OperationsMetrics metric(
            List<OperationsMart> marts,
            PeriodKey periodKey,
            String src,
            String dst,
            VehicleType type,
            RelocationStrategy strategy) {
        return marts.stream()
                .filter(m -> m.periodKey().equals(periodKey))
                .flatMap(m -> m.items().stream())
                .filter(i -> i.sourceZoneId().equals(new ZoneId(src))
                        && i.targetZoneId().equals(new ZoneId(dst))
                        && i.vehicleType() == type
                        && i.strategy() == strategy)
                .findFirst()
                .orElseThrow();
    }
}
