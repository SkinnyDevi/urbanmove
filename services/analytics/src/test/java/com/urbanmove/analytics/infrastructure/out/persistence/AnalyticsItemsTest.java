package com.urbanmove.analytics.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;
import com.urbanmove.analytics.architecture.model.demand.BalanceStatus;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.maintenance.CompletedByWork;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.WithdrawalsByReason;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import java.time.Instant;
import org.junit.jupiter.api.Test;

final class AnalyticsItemsTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00.000Z");

    @Test
    void roundTripsSummaryAndDemandIncludingNullVehicleTypeAndGsi1() {
        AnalyticsSummary summary = new AnalyticsSummary(
                PeriodType.DAY,
                new PeriodId("2026-11-09"),
                NOW,
                new AnalyticsSummary.FleetSummary(10, 6, 1, 1, 1, 1, 0),
                new AnalyticsSummary.UsersSummary(20, 8),
                new AnalyticsSummary.ReservationsSummary(12, 2, 1, 0.1667, 0.25),
                new AnalyticsSummary.RidesSummary(15, 14.5, 2.35, 35.25),
                new AnalyticsSummary.MaintenanceSummary(1, 1, 4, 1.5),
                new AnalyticsSummary.OperationsSummary(3, 2, 1, 45.0),
                new AnalyticsSummary.DemandSummary(2, 34));
        assertEquals(summary, AnalyticsItems.summaryFromItem(AnalyticsItems.toItem(summary)));

        DemandSlot hotspotSlot = new DemandSlot(
                new InstantRange(
                        Instant.parse("2026-11-09T10:00:00Z"),
                        Instant.parse("2026-11-09T11:00:00Z")),
                new ZoneId("zone-centro"),
                null,
                1,
                14,
                9,
                5,
                true,
                BalanceStatus.DEFICIT,
                2,
                null);
        var demandItem = AnalyticsItems.toItem(hotspotSlot, NOW);
        assertEquals(DemandGrain.ZONE_HOUR, AnalyticsItems.demandGrainFromItem(demandItem));
        assertEquals("DM_DEMAND#HOUR#2026-11-09T10:00:00.000Z", demandItem.get(AnalyticsTable.PK).s());
        assertEquals("DM_DEMAND#HOTSPOTS#2026-11-09T10:00:00.000Z", demandItem.get(AnalyticsTable.GSI1_PK).s());
        assertEquals(hotspotSlot, AnalyticsItems.demandSlotFromItem(demandItem));
    }

    @Test
    void roundTripsFleetMaintenanceOperationsRidesReservationsAndUsers() {
        FleetStateBreakdown orphanFleet = new FleetStateBreakdown(
                ZoneRef.NONE, VehicleType.BIKE, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0);
        var fleetItem = AnalyticsItems.toItem(orphanFleet, NOW, NOW);
        assertFalse(fleetItem.containsKey("zoneId"));
        assertEquals(orphanFleet, AnalyticsItems.fleetFromItem(fleetItem));

        MaintenanceMetrics maintenance = new MaintenanceMetrics(
                new ZoneId("zone-centro"),
                VehicleType.SCOOTER,
                3,
                1,
                2,
                new WithdrawalsByReason(1, 1, 0, 0, 0),
                2,
                new CompletedByWork(1, 1, 0),
                3600L,
                1800.0,
                0.5);
        assertEquals(
                maintenance,
                AnalyticsItems.maintenanceFromItem(
                        AnalyticsItems.toItem(PeriodType.DAY, new PeriodId("2026-11-09"), maintenance, NOW)));

        OperationsMetrics ops = new OperationsMetrics(
                new ZoneId("zone-norte"),
                new ZoneId("zone-centro"),
                VehicleType.BIKE,
                RelocationStrategy.THRESHOLD_RULE,
                4,
                3,
                1,
                0.75,
                12,
                9,
                1800L,
                600.0,
                120L,
                40.0,
                2,
                0.6667);
        assertEquals(
                ops,
                AnalyticsItems.operationsFromItem(
                        AnalyticsItems.toItem(PeriodType.DAY, new PeriodId("2026-11-09"), ops, NOW)));

        RideMetrics rideWithoutDistance = new RideMetrics(
                new ZoneId("zone-centro"),
                new ZoneId("zone-puerto"),
                VehicleType.BIKE,
                new TimeSlotLabel("06-10"),
                5,
                3000L,
                600.0,
                10.0,
                null,
                null,
                12.5,
                2.5);
        RideMetrics roundTrippedRide = AnalyticsItems.ridesFromItem(
                AnalyticsItems.toItem(PeriodType.DAY, new PeriodId("2026-11-09"), rideWithoutDistance, NOW));
        assertEquals(rideWithoutDistance, roundTrippedRide);
        assertNull(roundTrippedRide.totalDistanceKm());
        assertNull(roundTrippedRide.avgDistanceKm());

        ReservationMetrics reservation = new ReservationMetrics(
                new ZoneId("zone-centro"),
                VehicleType.SCOOTER,
                10,
                0,
                2,
                3,
                5,
                0.3,
                0.2,
                0.5,
                0.0,
                null);
        assertEquals(
                reservation,
                AnalyticsItems.reservationsFromItem(
                        AnalyticsItems.toItem(PeriodType.DAY, new PeriodId("2026-11-09"), reservation, NOW)));

        UsersSummary usersSummary = new UsersSummary(10, 4, 8, 1, 2);
        assertEquals(
                usersSummary,
                AnalyticsItems.usersSummaryFromItem(
                        AnalyticsItems.toSummaryItem(PeriodType.DAY, new PeriodId("2026-11-09"), usersSummary, NOW)));

        UserMetrics user = new UserMetrics(
                new UserId("usr-42"), Role.USER, 2, 0, 1, 1, 900L, 3.2, 2.4, true, null);
        assertEquals(
                user,
                AnalyticsItems.userFromItem(
                        AnalyticsItems.toItem(PeriodType.DAY, new PeriodId("2026-11-09"), user, NOW)));
    }

    @Test
    void encodesAndDecodesUserCursorSafely() {
        String encoded = UserCursor.encode(50);
        assertEquals(50, UserCursor.decode(encoded));
        assertThrows(IllegalArgumentException.class, () -> UserCursor.encode(-1));
        assertThrows(IllegalArgumentException.class, () -> UserCursor.decode("invalid-cursor"));
    }
}
