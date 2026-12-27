package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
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

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DynamoAnalyticsMartStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00.000Z");

    @Test
    void writesAllSevenMartsSummaryAndLatestPointerWithExpectedKeysAndSparseGsi1() {
        List<PutItemRequest> requests = new ArrayList<>();
        DynamoAnalyticsMartStore store = new DynamoAnalyticsMartStore(stubDynamo(requests), "urbanmove-analytics");

        store.saveDemand(new DemandMart(
                DemandMart.DemandGrain.ZONE_HOUR_TYPE, NOW, DemandMart.DemandThresholds.DEFAULT,
                List.of(
                        new DemandMart.DemandSlot(
                                Instant.parse("2026-11-09T08:00:00.000Z"),
                                Instant.parse("2026-11-09T09:00:00.000Z"),
                                new ZoneId("las-canteras"), VehicleType.BIKE,
                                1, 12, 10, 2, true, DemandMart.BalanceStatus.DEFICIT, 2, 0),
                        new DemandMart.DemandSlot(
                                Instant.parse("2026-11-09T08:00:00.000Z"),
                                Instant.parse("2026-11-09T09:00:00.000Z"),
                                new ZoneId("triana"), VehicleType.BIKE,
                                7, 2, 2, 0, false, DemandMart.BalanceStatus.SURPLUS, 0, 1))));

        store.saveFleet(new FleetMart(NOW, NOW, List.of(
                new FleetMart.FleetStateBreakdown(
                        ZoneRef.NONE, VehicleType.SCOOTER, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0))));

        PeriodKey day = new PeriodKey(PeriodType.DAY, "2026-11-09");
        store.saveMaintenance(new MaintenanceMart(day, NOW, List.of(
                new MaintenanceMart.MaintenanceMetrics(
                        new ZoneId("triana"), VehicleType.BIKE, 1, 0, 0,
                        MaintenanceMart.WithdrawalsByReason.ZERO, 0, MaintenanceMart.CompletedByWork.ZERO,
                        0L, 0.0, 0.0))));

        store.saveOperations(new OperationsMart(day, NOW, List.of(
                new OperationsMart.OperationsMetrics(
                        new ZoneId("triana"), new ZoneId("las-canteras"), VehicleType.BIKE,
                        RelocationStrategy.THRESHOLD_RULE, 1, 1, 0, 1.0, 2, 2, 600L, 600.0, 0L, 0.0, 1, 1.0))));

        store.saveRides(new RidesMart(day, NOW, List.of(
                new RidesMart.RideMetrics(
                        new ZoneId("triana"), new ZoneId("las-canteras"), VehicleType.BIKE, "06-10",
                        1, 600L, 600.0, 10.0, 2.0, 2.0, 3.0, 3.0))));

        store.saveReservations(new ReservationsMart(day, NOW, List.of(
                new ReservationsMart.ReservationMetrics(
                        new ZoneId("triana"), VehicleType.BIKE, 1, 1, 0, 0, 0, 0.0, 0.0, 0.0, 1.0, 60.0))));

        store.saveUsers(new UsersMart(day, NOW,
                new UsersMart.UsersSummary(1, 1, 1, 0, 0),
                List.of(new UsersMart.UserMetrics(
                        new UserId("usr-001"), UserRole.USER, 1, 0, 0, 1, 600L, 2.0, 3.0, true, NOW))));

        store.saveSummary(new SummarySnapshot(
                day, NOW,
                SummarySnapshot.FleetSummary.ZERO,
                SummarySnapshot.UsersSummary.ZERO,
                SummarySnapshot.ReservationsSummary.ZERO,
                SummarySnapshot.RidesSummary.ZERO,
                SummarySnapshot.MaintenanceSummary.ZERO,
                SummarySnapshot.OperationsSummary.ZERO,
                SummarySnapshot.DemandSummary.ZERO));

        store.saveLatestPeriod(day);

        // 2 demand + 1 fleet + 1 maint + 1 ops + 1 rides + 1 res + 2 users (meta + 1) + 1 summary + 1 latest = 11
        assertEquals(11, requests.size());

        PutItemRequest hotspotItem = requests.get(0);
        assertEquals("DM_DEMAND#HOUR#2026-11-09T08:00:00.000Z", hotspotItem.item().get("pk").s());
        assertEquals("ZONE#las-canteras#TYPE#BIKE", hotspotItem.item().get("sk").s());
        assertEquals("2026-11-09T08:00:00.000Z", hotspotItem.item().get("timeSlotStart").s());
        assertEquals("2026-11-09T09:00:00.000Z", hotspotItem.item().get("timeSlotEnd").s());
        assertEquals("DM_DEMAND#HOTSPOTS#2026-11-09T08:00:00.000Z", hotspotItem.item().get("gsi1pk").s());
        assertEquals("0002#las-canteras#BIKE", hotspotItem.item().get("gsi1sk").s());

        PutItemRequest nonHotspotItem = requests.get(1);
        assertFalse(nonHotspotItem.item().containsKey("gsi1pk"));

        PutItemRequest orphanFleet = requests.get(2);
        assertEquals("DM_FLEET#CURRENT", orphanFleet.item().get("pk").s());
        assertEquals("ZONE#NONE#TYPE#SCOOTER", orphanFleet.item().get("sk").s());
        assertFalse(orphanFleet.item().containsKey("zoneId"));

        assertEquals("DM_MAINTENANCE#DAY#2026-11-09", requests.get(3).item().get("pk").s());
        assertEquals("DM_OPERATIONS#DAY#2026-11-09", requests.get(4).item().get("pk").s());
        assertEquals("DM_RIDES#DAY#2026-11-09", requests.get(5).item().get("pk").s());
        assertEquals("DM_RESERVATIONS#DAY#2026-11-09", requests.get(6).item().get("pk").s());
        assertEquals("SUMMARY#META", requests.get(7).item().get("sk").s());
        assertEquals("DM_USERS#RANKING#DAY#2026-11-09", requests.get(8).item().get("gsi1pk").s());
        assertEquals("DM_SUMMARY#DAY#2026-11-09", requests.get(9).item().get("pk").s());
        assertEquals("SUMMARY#META", requests.get(9).item().get("sk").s());
        assertEquals("META#LATEST_PERIOD#DAY", requests.get(10).item().get("pk").s());
        assertTrue(requests.stream().allMatch(r -> "urbanmove-analytics".equals(r.tableName())));
    }

    private static DynamoDbClient stubDynamo(List<PutItemRequest> requests) {
        return (DynamoDbClient) Proxy.newProxyInstance(
                DynamoDbClient.class.getClassLoader(),
                new Class<?>[]{DynamoDbClient.class},
                (proxy, method, args) -> {
                    if ("putItem".equals(method.getName())) {
                        requests.add((PutItemRequest) args[0]);
                        return PutItemResponse.builder().build();
                    }
                    if ("close".equals(method.getName())) {
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
