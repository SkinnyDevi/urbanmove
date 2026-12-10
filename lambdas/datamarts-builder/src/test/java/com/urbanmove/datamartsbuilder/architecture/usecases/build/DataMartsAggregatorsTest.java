package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DataMartsAggregatorsTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void demandAggregatorTracksDayMinus1PurchasesQuietHoursAndHotspotsWithoutDoubleCounting() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                event("e-p1", "2026-11-08T10:00:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-001", "vehicleType", "BIKE", "initialZoneId", "zone-a")),
                event("e-p2", "2026-11-08T10:05:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-002", "vehicleType", "BIKE", "initialZoneId", "zone-a")),
                // 11 demand signals in hour 08:00-09:00: 10 reservations + 1 direct ride; converted RideStarted must NOT add
                event("e-r01", "2026-11-09T08:01:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-01", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:16:00Z")),
                event("e-c01", "2026-11-09T08:02:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-01", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r02", "2026-11-09T08:03:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-02", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:18:00Z")),
                event("e-c02", "2026-11-09T08:04:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-02", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r03", "2026-11-09T08:05:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-03", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:20:00Z")),
                event("e-c03", "2026-11-09T08:06:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-03", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r04", "2026-11-09T08:07:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-04", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:22:00Z")),
                event("e-c04", "2026-11-09T08:08:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-04", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r05", "2026-11-09T08:09:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-05", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:24:00Z")),
                event("e-c05", "2026-11-09T08:10:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-05", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r06", "2026-11-09T08:11:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-06", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:26:00Z")),
                event("e-c06", "2026-11-09T08:12:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-06", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r07", "2026-11-09T08:13:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-07", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:28:00Z")),
                event("e-c07", "2026-11-09T08:14:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-07", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r08", "2026-11-09T08:15:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-08", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:30:00Z")),
                event("e-c08", "2026-11-09T08:16:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-08", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r09", "2026-11-09T08:17:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-09", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:32:00Z")),
                event("e-c09", "2026-11-09T08:18:00Z", "ReservationCancelled", Map.of(
                        "reservationId", "res-09", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a")),
                event("e-r10", "2026-11-09T08:19:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-10", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:34:00Z")),
                // Converted ride -> does NOT count as extra signal
                event("e-s10", "2026-11-09T08:20:00Z", "RideStarted", Map.of(
                        "rideId", "ride-10", "vehicleId", "veh-001", "vehicleType", "BIKE",
                        "userId", "usr-1", "reservationId", "res-10", "originZoneId", "zone-a",
                        "startedAt", "2026-11-09T08:20:00Z")),
                // Direct ride -> DOES count as signal #11
                event("e-s11", "2026-11-09T08:21:00Z", "RideStarted", rideStartedPayload(
                        "ride-11", "veh-002", "BIKE", "usr-2", null, "zone-a", "2026-11-09T08:21:00Z")),
                // Quiet hour 09:00-10:00 has zero events; hour 10:00-11:00 finishes ride-11
                event("e-f11", "2026-11-09T10:15:00Z", "RideFinished", Map.of(
                        "rideId", "ride-11", "vehicleId", "veh-002", "vehicleType", "BIKE",
                        "userId", "usr-2", "originZoneId", "zone-a", "destinationZoneId", "zone-a",
                        "startedAt", "2026-11-09T08:21:00Z", "finishedAt", "2026-11-09T10:15:00Z",
                        "durationSeconds", 6840, "preliminaryCost", Map.of("amount", 4.5, "currency", "EUR")))));

        DemandMartAggregator.DemandPair pair = new DemandMartAggregator().aggregate(events, Map.of(), GENERATED_AT);

        assertEquals(3, pair.zoneHourRollup().items().size());
        DemandMart.DemandSlot h08 = pair.zoneHourRollup().items().get(0);
        assertEquals(Instant.parse("2026-11-09T08:00:00Z"), h08.start());
        assertNull(h08.vehicleType());
        assertEquals(0, h08.availableAtEnd());
        assertEquals(11, h08.demandSignals());
        assertEquals(10, h08.reservationsCount());
        assertEquals(1, h08.directRidesCount());
        assertTrue(h08.hotspot());
        assertEquals(DemandMart.BalanceStatus.DEFICIT, h08.balanceStatus());
        assertEquals(3, h08.deficitAmount());

        DemandMart.DemandSlot h09 = pair.zoneHourRollup().items().get(1);
        assertEquals(Instant.parse("2026-11-09T09:00:00Z"), h09.start());
        assertEquals(0, h09.availableAtEnd());
        assertEquals(0, h09.demandSignals());
        assertFalse(h09.hotspot());

        DemandMart.DemandSlot h10 = pair.zoneHourRollup().items().get(2);
        assertEquals(1, h10.availableAtEnd());
    }

    @Test
    void fleetAndMaintenanceHandleDeferredLowBatteryAndRetirementWithoutDistortingMttr() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                event("e1", "2026-11-09T08:00:00Z", "VehiclePurchased", Map.of(
                        "vehicleId", "veh-001", "vehicleType", "SCOOTER", "initialZoneId", "zone-a")),
                event("e2", "2026-11-09T08:01:00Z", "RideStarted", rideStartedPayload(
                        "ride-1", "veh-001", "SCOOTER", "usr-1", null, "zone-a", "2026-11-09T08:01:00Z")),
                // Battery low while IN_USE -> deferred
                event("e3", "2026-11-09T08:05:00Z", "VehicleBatteryLow", Map.of(
                        "vehicleId", "veh-001", "vehicleType", "SCOOTER", "batteryLevel", 10, "threshold", 15,
                        "zoneId", "zone-a")),
                event("e4", "2026-11-09T08:15:00Z", "RideFinished", Map.of(
                        "rideId", "ride-1", "vehicleId", "veh-001", "vehicleType", "SCOOTER", "userId", "usr-1",
                        "originZoneId", "zone-a", "destinationZoneId", "zone-b",
                        "startedAt", "2026-11-09T08:01:00Z", "finishedAt", "2026-11-09T08:15:00Z",
                        "durationSeconds", 840, "preliminaryCost", Map.of("amount", 2.0, "currency", "EUR"))),
                event("e5", "2026-11-09T08:20:00Z", "VehicleWithdrawnForMaintenance", Map.of(
                        "vehicleId", "veh-001", "vehicleType", "SCOOTER", "maintenanceOrderId", "mnt-1",
                        "reason", "LOW_BATTERY", "zoneId", "zone-b")),
                // Retired while WITHDRAWN -> leaves withdrawnPendingCount without incrementing completedOrders or MTTR
                event("e6", "2026-11-09T09:00:00Z", "VehicleRetired", Map.of(
                        "vehicleId", "veh-001", "vehicleType", "SCOOTER", "reason", "Frame damaged")),
                // Orphan retired -> ZoneRef.NONE
                event("e7", "2026-11-09T09:05:00Z", "VehicleRetired", Map.of(
                        "vehicleId", "veh-999", "vehicleType", "BIKE", "reason", "Lost"))));

        Map<VehicleId, VehicleTracker> fleet = new LinkedHashMap<>();
        for (TrustedEvent event : events) {
            FleetStateReplayer.apply(fleet, event);
        }

        FleetMart fleetMart = new FleetMartAggregator().aggregate(
                fleet, Instant.parse("2026-11-09T09:05:00Z"), GENERATED_AT);
        assertEquals(2, fleetMart.items().size());
        var orphan = fleetMart.items().get(0);
        assertEquals(ZoneRef.NONE, orphan.zoneId());
        assertEquals(1, orphan.retiredCount());
        assertEquals(0, orphan.activeFleetCount());

        var zoneB = fleetMart.items().get(1);
        assertEquals(new ZoneId("zone-b"), zoneB.zoneId());
        assertEquals(1, zoneB.retiredCount());
        assertEquals(0, zoneB.withdrawnCount());

        List<MaintenanceMart> mntMarts = new MaintenanceMartAggregator().aggregate(events, fleet, GENERATED_AT);
        MaintenanceMart allMnt = mntMarts.stream()
                .filter(m -> m.periodKey().equals(PeriodKey.all()))
                .findFirst()
                .orElseThrow();
        MaintenanceMart.MaintenanceMetrics zoneBMnt = allMnt.items().stream()
                .filter(m -> m.zoneId().equals(new ZoneId("zone-b")))
                .findFirst()
                .orElseThrow();
        assertEquals(0, zoneBMnt.withdrawnPendingCount());
        assertEquals(0, zoneBMnt.completedOrdersCount());
        assertEquals(0.0, zoneBMnt.mttrSeconds());
        assertEquals(1, zoneBMnt.withdrawalsByReason().lowBattery());
    }

    @Test
    void operationsRidesReservationsUsersAndSummaryAggregatorsComputeExactMetrics() {
        List<TrustedEvent> events = EventOrdering.sort(List.of(
                event("u1", "2026-11-09T08:00:00Z", "VehicleReserved", Map.of(
                        "reservationId", "res-1", "vehicleId", "veh-1", "vehicleType", "BIKE",
                        "userId", "usr-1", "zoneId", "zone-a", "expiresAt", "2026-11-09T08:15:00Z")),
                // UserRegistered arrives AFTER activity -> role must reconcile to ADMIN
                event("u2", "2026-11-09T08:05:00Z", "UserRegistered", Map.of(
                        "userId", "usr-1", "emailHash", "a".repeat(64), "fullNameHash", "b".repeat(64),
                        "role", "admin")),
                event("u3", "2026-11-09T08:02:00Z", "RideStarted", rideStartedPayload(
                        "ride-1", "veh-1", "BIKE", "usr-1", "res-1", "zone-a", "2026-11-09T08:02:00Z")),
                event("u4", "2026-11-09T08:12:00Z", "RideFinished", Map.of(
                        "rideId", "ride-1", "vehicleId", "veh-1", "vehicleType", "BIKE", "userId", "usr-1",
                        "originZoneId", "zone-a", "destinationZoneId", "zone-b",
                        "startedAt", "2026-11-09T08:02:00Z", "finishedAt", "2026-11-09T08:12:00Z",
                        "durationSeconds", 600, "preliminaryCost", Map.of("amount", 3.5, "currency", "EUR"))),
                event("o1", "2026-11-09T08:20:00Z", "RelocationOrderCreated", Map.of(
                        "relocationOrderId", "rel-1", "sourceZoneId", "zone-b", "targetZoneId", "zone-a",
                        "vehicleType", "BIKE", "quantity", 2, "strategy", "PREDICTIVE_MODEL")),
                event("o2", "2026-11-09T08:40:00Z", "RelocationOrderCompleted", Map.of(
                        "relocationOrderId", "rel-1", "sourceZoneId", "zone-b", "targetZoneId", "zone-a",
                        "vehicleType", "BIKE", "vehicleIds", List.of("veh-1", "veh-2"),
                        "createdAt", "2026-11-09T08:20:00Z", "completedAt", "2026-11-09T08:40:00Z",
                        "delaySeconds", 0))));

        var opsMarts = new OperationsMartAggregator().aggregate(events, new HashMap<>(), GENERATED_AT);
        OperationsMart opsAll = opsMarts.stream().filter(m -> m.periodKey().equals(PeriodKey.all())).findFirst().orElseThrow();
        OperationsMart.OperationsMetrics opsItem = opsAll.items().getFirst();
        assertEquals(RelocationStrategy.PREDICTIVE_MODEL, opsItem.strategy());
        assertEquals(1, opsItem.ordersCreatedCount());
        assertEquals(1, opsItem.ordersCompletedCount());
        assertEquals(0, opsItem.ordersPendingCount());
        assertEquals(1.0, opsItem.completionRate());
        assertEquals(1200L, opsItem.totalExecutionSeconds());
        assertEquals(1.0, opsItem.onTimeRate());

        var ridesMarts = new RidesMartAggregator().aggregate(events, GENERATED_AT);
        RidesMart ridesAll = ridesMarts.stream().filter(m -> m.periodKey().equals(PeriodKey.all())).findFirst().orElseThrow();
        RidesMart.RideMetrics rideItem = ridesAll.items().getFirst();
        assertEquals("06-10", rideItem.timeSlotLabel());
        assertEquals(10.0, rideItem.avgDurationMinutes());
        assertNull(rideItem.totalDistanceKm());
        assertNull(rideItem.avgDistanceKm());
        assertEquals(3.5, rideItem.avgCostEur());

        var resMarts = new ReservationsMartAggregator().aggregate(events, new HashMap<>(), GENERATED_AT);
        ReservationsMart resAll = resMarts.stream().filter(m -> m.periodKey().equals(PeriodKey.all())).findFirst().orElseThrow();
        ReservationsMart.ReservationMetrics resItem = resAll.items().getFirst();
        assertEquals(1, resItem.createdCount());
        assertEquals(1, resItem.convertedCount());
        assertEquals(1.0, resItem.conversionRate());
        assertEquals(120.0, resItem.avgReservationLeadSeconds());

        var usersMarts = new UsersMartAggregator().aggregate(events, new HashMap<>(), GENERATED_AT);
        UsersMart usersAll = usersMarts.stream().filter(m -> m.periodKey().equals(PeriodKey.all())).findFirst().orElseThrow();
        assertEquals(1, usersAll.summary().registeredUsersCount());
        assertEquals(1, usersAll.summary().activeUsersCount());
        UsersMart.UserMetrics userItem = usersAll.items().getFirst();
        assertEquals(new UserId("usr-1"), userItem.userId());
        assertEquals(UserRole.ADMIN, userItem.role());
        assertTrue(userItem.isActive());
        assertEquals(3.5, userItem.totalSpendEur());

        DemandMartAggregator.DemandPair demandPair = new DemandMartAggregator().aggregate(events, Map.of(), GENERATED_AT);
        FleetMart fleetMart = new FleetMartAggregator().aggregate(Map.of(), GENERATED_AT, GENERATED_AT);
        List<SummarySnapshot> summaries = new SummarySnapshotBuilder().buildAll(
                fleetMart, demandPair.byType(), usersMarts, resMarts, ridesMarts, List.of(), opsMarts, GENERATED_AT);
        SummarySnapshot allSummary = summaries.stream()
                .filter(s -> s.periodKey().equals(PeriodKey.all()))
                .findFirst()
                .orElseThrow();
        assertEquals(1, allSummary.users().activeUsersCount());
        assertEquals(1, allSummary.rides().totalRidesCount());
        assertEquals(1, allSummary.operations().ordersCompletedCount());
    }

    private static Map<String, Object> rideStartedPayload(
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String reservationId,
            String originZoneId,
            String startedAt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("rideId", rideId);
        map.put("vehicleId", vehicleId);
        map.put("vehicleType", vehicleType);
        map.put("userId", userId);
        map.put("reservationId", reservationId);
        map.put("originZoneId", originZoneId);
        map.put("startedAt", startedAt);
        return map;
    }

    private static TrustedEvent event(
            String eventId, String timestamp, String eventType, Map<String, Object> payload) {
        Instant ts = Instant.parse(timestamp);
        return new TrustedEvent(
                new EventEnvelope(eventId, ts, "urbanmove.test", eventType, "1.0.0", "corr-" + eventId),
                ts,
                false,
                payload);
    }
}
