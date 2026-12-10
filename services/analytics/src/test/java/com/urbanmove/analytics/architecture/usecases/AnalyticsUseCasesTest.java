package com.urbanmove.analytics.architecture.usecases;

import com.urbanmove.analytics.architecture.fakes.InMemoryDemandMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryFleetMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryMaintenanceMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryOperationsMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryReservationsMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryRidesMartReader;
import com.urbanmove.analytics.architecture.fakes.InMemorySummaryReader;
import com.urbanmove.analytics.architecture.fakes.InMemoryUsersMartReader;
import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.RoleSet;
import com.urbanmove.analytics.architecture.model.access.ServiceId;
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
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;
import com.urbanmove.analytics.architecture.usecases.demand.GetDemandDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.fleet.GetFleetDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.maintenance.GetMaintenanceDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.operations.GetOperationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.reservations.GetReservationsDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.rides.GetRidesDataMartUseCase;
import com.urbanmove.analytics.architecture.usecases.summary.GetAnalyticsSummaryUseCase;
import com.urbanmove.analytics.architecture.usecases.users.GetUsersDataMartUseCase;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class AnalyticsUseCasesTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final Caller HUMAN_USER = new Caller.Human(new UserId("usr-1"), RoleSet.of(Role.USER));
    private static final Caller SERVICE_USER = new Caller.Service(new ServiceId("svc-public"), RoleSet.of(Role.USER));
    private static final Caller HUMAN_MAINTENANCE =
            new Caller.Human(new UserId("usr-2"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller SERVICE_MAINTENANCE =
            new Caller.Service(new ServiceId("svc-ops"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller HUMAN_ADMIN = new Caller.Human(new UserId("usr-3"), RoleSet.of(Role.ADMIN));
    private static final Caller SERVICE_ADMIN =
            new Caller.Service(new ServiceId("svc-dashboard"), RoleSet.of(Role.ADMIN));

    private static final ZoneId ZONE_A = new ZoneId("zone-a");
    private static final ZoneId ZONE_B = new ZoneId("zone-b");
    private static final PeriodId DAY_08 = new PeriodId("2026-11-08");
    private static final PeriodId DAY_09 = new PeriodId("2026-11-09");

    @Test
    void summaryUseCaseEnforcesRolesResolvesLatestAndFallsBackToEmptySummary() {
        InMemorySummaryReader reader = new InMemorySummaryReader();
        AnalyticsSummary stored = new AnalyticsSummary(
                PeriodType.DAY,
                DAY_09,
                NOW,
                new AnalyticsSummary.FleetSummary(10, 6, 1, 2, 1, 0, 0),
                new AnalyticsSummary.UsersSummary(5, 4),
                new AnalyticsSummary.ReservationsSummary(8, 1, 1, 0.125, 0.25),
                new AnalyticsSummary.RidesSummary(6, 12.5, 3.0, 18.0),
                new AnalyticsSummary.MaintenanceSummary(1, 0, 2, 1.5),
                new AnalyticsSummary.OperationsSummary(2, 1, 1, 45.0),
                new AnalyticsSummary.DemandSummary(1, 14));
        reader.save(stored);

        var useCase = new GetAnalyticsSummaryUseCase(reader, CLOCK);

        assertInstanceOf(GetAnalyticsSummary.Result.Forbidden.class,
                useCase.execute(new GetAnalyticsSummary.Query(null, PeriodType.DAY, DAY_09)));
        assertInstanceOf(GetAnalyticsSummary.Result.Forbidden.class,
                useCase.execute(new GetAnalyticsSummary.Query(HUMAN_USER, PeriodType.DAY, DAY_09)));
        assertInstanceOf(GetAnalyticsSummary.Result.Forbidden.class,
                useCase.execute(new GetAnalyticsSummary.Query(SERVICE_USER, PeriodType.DAY, DAY_09)));
        assertEquals(0, reader.callCount());

        var fromDefault = assertInstanceOf(GetAnalyticsSummary.Result.Success.class,
                useCase.execute(new GetAnalyticsSummary.Query(SERVICE_MAINTENANCE, null, null)));
        assertEquals(stored, fromDefault.summary());

        var fromAdmin = assertInstanceOf(GetAnalyticsSummary.Result.Success.class,
                useCase.execute(new GetAnalyticsSummary.Query(HUMAN_ADMIN, PeriodType.DAY, DAY_09)));
        assertEquals(stored, fromAdmin.summary());

        var missingExplicit = assertInstanceOf(GetAnalyticsSummary.Result.Success.class,
                useCase.execute(new GetAnalyticsSummary.Query(HUMAN_MAINTENANCE, PeriodType.WEEK, new PeriodId("2026-W46"))));
        assertEquals(PeriodType.WEEK, missingExplicit.summary().periodType());
        assertEquals(new PeriodId("2026-W46"), missingExplicit.summary().period());
        assertEquals(0, missingExplicit.summary().fleet().totalVehicles());

        var missingOmitted = assertInstanceOf(GetAnalyticsSummary.Result.Success.class,
                useCase.execute(new GetAnalyticsSummary.Query(SERVICE_ADMIN, PeriodType.MONTH, null)));
        assertEquals(PeriodId.ALL, missingOmitted.summary().period());
        assertEquals(NOW, missingOmitted.summary().generatedAt());
    }

    @Test
    void usersUseCaseAllowsOnlyAdminAppliesDefaultsSortsAndPaginatesWithCursors() {
        InMemoryUsersMartReader reader = new InMemoryUsersMartReader(NOW);
        UserMetrics u1 = new UserMetrics(new UserId("usr-1"), Role.USER, 5, 1, 0, 4, 1200, 4.0, 12.0, true, NOW);
        UserMetrics u2 = new UserMetrics(new UserId("usr-2"), Role.USER, 8, 4, 1, 2, 600, 2.0, 25.0, true, NOW);
        UserMetrics u3 = new UserMetrics(new UserId("usr-3"), Role.MAINTENANCE, 1, 0, 2, 6, 1800, 6.0, 8.0, true, NOW);
        reader.putPeriod(
                PeriodType.DAY,
                DAY_09,
                new UsersSummary(3, 3, 12, 5, 3),
                List.of(u1, u2, u3));

        var useCase = new GetUsersDataMartUseCase(reader);

        for (Caller rejected : List.of(HUMAN_USER, SERVICE_USER, HUMAN_MAINTENANCE, SERVICE_MAINTENANCE)) {
            assertInstanceOf(GetUsersDataMart.Result.Forbidden.class,
                    useCase.execute(new GetUsersDataMart.Query(rejected, PeriodType.DAY, DAY_09, UserSortField.RIDES_COUNT, 10, null)));
        }
        assertInstanceOf(GetUsersDataMart.Result.Forbidden.class,
                useCase.execute(new GetUsersDataMart.Query(null, PeriodType.DAY, DAY_09, UserSortField.RIDES_COUNT, 10, null)));
        assertEquals(0, reader.callCount());

        // Defaults: periodType=DAY, sortBy=RIDES_COUNT, limit=50
        var pageDefault = assertInstanceOf(GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(SERVICE_ADMIN, null, null, null, 0, null)));
        assertEquals(DAY_09, pageDefault.page().period());
        assertEquals(List.of(u3, u1, u2), pageDefault.page().items());
        assertNull(pageDefault.page().nextCursor());

        // Cursor pagination sorted by TOTAL_SPEND_EUR with limit=2
        var page1 = assertInstanceOf(GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(HUMAN_ADMIN, PeriodType.DAY, DAY_09, UserSortField.TOTAL_SPEND_EUR, 2, null)));
        assertEquals(List.of(u2, u1), page1.page().items());
        assertNotNull(page1.page().nextCursor());

        var page2 = assertInstanceOf(GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(HUMAN_ADMIN, PeriodType.DAY, DAY_09, UserSortField.TOTAL_SPEND_EUR, 2, page1.page().nextCursor())));
        assertEquals(List.of(u3), page2.page().items());
        assertNull(page2.page().nextCursor());

        var byCancellations = assertInstanceOf(GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(HUMAN_ADMIN, PeriodType.DAY, DAY_09, UserSortField.CANCELLATIONS_COUNT, 10, null)));
        assertEquals(List.of(u2, u1, u3), byCancellations.page().items());
    }

    @Test
    void demandUseCaseFiltersByGrainZoneTypeRangeAndHotspots() {
        InMemoryDemandMartReader reader = new InMemoryDemandMartReader(NOW);
        Instant h08 = Instant.parse("2026-11-09T08:00:00Z");
        Instant h09 = Instant.parse("2026-11-09T09:00:00Z");
        Instant h10 = Instant.parse("2026-11-09T10:00:00Z");

        DemandSlot hotspotBike = new DemandSlot(
                new InstantRange(h08, h09), ZONE_A, VehicleType.BIKE, 1, 12, 10, 2, true, BalanceStatus.DEFICIT, 2, 0);
        DemandSlot balancedScooter = new DemandSlot(
                new InstantRange(h09, h10), ZONE_A, VehicleType.SCOOTER, 4, 3, 2, 1, false, BalanceStatus.BALANCED, 0, 0);
        DemandSlot rollupSlot = new DemandSlot(
                new InstantRange(h08, h09), ZONE_A, null, 5, 12, 10, 2, false, BalanceStatus.BALANCED, 0, 0);
        reader.addSlot(DemandGrain.ZONE_HOUR_TYPE, hotspotBike)
                .addSlot(DemandGrain.ZONE_HOUR_TYPE, balancedScooter)
                .addSlot(DemandGrain.ZONE_HOUR, rollupSlot);

        var useCase = new GetDemandDataMartUseCase(reader);

        assertInstanceOf(GetDemandDataMart.Result.Forbidden.class,
                useCase.execute(new GetDemandDataMart.Query(null, null, null, null, null, false)));
        assertInstanceOf(GetDemandDataMart.Result.Forbidden.class,
                useCase.execute(new GetDemandDataMart.Query(HUMAN_USER, null, null, null, null, false)));
        assertInstanceOf(GetDemandDataMart.Result.Forbidden.class,
                useCase.execute(new GetDemandDataMart.Query(SERVICE_USER, null, null, null, null, false)));
        assertEquals(0, reader.callCount());

        var defaults = assertInstanceOf(GetDemandDataMart.Result.Success.class,
                useCase.execute(new GetDemandDataMart.Query(HUMAN_MAINTENANCE, null, null, null, null, false)));
        assertEquals(DemandGrain.ZONE_HOUR_TYPE, defaults.view().grain());
        assertEquals(2, defaults.view().items().size());

        var onlyHotspots = assertInstanceOf(GetDemandDataMart.Result.Success.class,
                useCase.execute(new GetDemandDataMart.Query(SERVICE_ADMIN, DemandGrain.ZONE_HOUR_TYPE, ZONE_A, VehicleType.BIKE,
                        new InstantRange(h08, h08), true)));
        assertEquals(List.of(hotspotBike), onlyHotspots.view().items());

        var rollup = assertInstanceOf(GetDemandDataMart.Result.Success.class,
                useCase.execute(new GetDemandDataMart.Query(HUMAN_ADMIN, DemandGrain.ZONE_HOUR, ZONE_A, null, InstantRange.UNBOUNDED, false)));
        assertEquals(List.of(rollupSlot), rollup.view().items());
    }

    @Test
    void fleetUseCaseEnforcesRolesAndFiltersByZoneAndVehicleTypeIncludingOrphans() {
        InMemoryFleetMartReader reader = new InMemoryFleetMartReader(NOW, NOW);
        FleetStateBreakdown orphan = new FleetStateBreakdown(
                ZoneRef.NONE, VehicleType.SCOOTER, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0);
        FleetStateBreakdown zoneABike = new FleetStateBreakdown(
                ZONE_A, VehicleType.BIKE, 5, 1, 2, 0, 0, 0, 0, 0, 0, 8, 8);
        FleetStateBreakdown zoneBScooter = new FleetStateBreakdown(
                ZONE_B, VehicleType.SCOOTER, 3, 0, 0, 1, 1, 0, 0, 0, 0, 5, 5);
        reader.addItem(zoneABike).addItem(zoneBScooter).addItem(orphan);

        var useCase = new GetFleetDataMartUseCase(reader);

        assertInstanceOf(GetFleetDataMart.Result.Forbidden.class,
                useCase.execute(new GetFleetDataMart.Query(HUMAN_USER, null, null)));
        assertInstanceOf(GetFleetDataMart.Result.Forbidden.class,
                useCase.execute(new GetFleetDataMart.Query(null, null, null)));
        assertEquals(0, reader.callCount());

        var all = assertInstanceOf(GetFleetDataMart.Result.Success.class,
                useCase.execute(new GetFleetDataMart.Query(SERVICE_MAINTENANCE, null, null)));
        assertEquals(List.of(orphan, zoneABike, zoneBScooter), all.view().items());

        var scooters = assertInstanceOf(GetFleetDataMart.Result.Success.class,
                useCase.execute(new GetFleetDataMart.Query(HUMAN_ADMIN, null, VehicleType.SCOOTER)));
        assertEquals(List.of(orphan, zoneBScooter), scooters.view().items());

        var zoneAOnly = assertInstanceOf(GetFleetDataMart.Result.Success.class,
                useCase.execute(new GetFleetDataMart.Query(HUMAN_MAINTENANCE, ZONE_A, VehicleType.BIKE)));
        assertEquals(List.of(zoneABike), zoneAOnly.view().items());
    }

    @Test
    void maintenanceUseCaseEnforcesRolesResolvesLatestPeriodAndFilters() {
        InMemoryMaintenanceMartReader reader = new InMemoryMaintenanceMartReader(NOW);
        MaintenanceMetrics m1 = new MaintenanceMetrics(
                ZONE_A, VehicleType.BIKE, 3, 1, 2,
                new WithdrawalsByReason(1, 1, 0, 0, 0), 2, new CompletedByWork(1, 1, 0), 3600, 1800.0, 0.5);
        MaintenanceMetrics m2 = new MaintenanceMetrics(
                ZONE_B, VehicleType.SCOOTER, 1, 0, 0,
                new WithdrawalsByReason(0, 0, 1, 0, 0), 1, new CompletedByWork(0, 0, 1), 1800, 1800.0, 0.5);
        reader.addItem(PeriodType.DAY, DAY_08, m2)
                .addItem(PeriodType.DAY, DAY_09, m1)
                .addItem(PeriodType.DAY, DAY_09, m2);

        var useCase = new GetMaintenanceDataMartUseCase(reader);

        assertInstanceOf(GetMaintenanceDataMart.Result.Forbidden.class,
                useCase.execute(new GetMaintenanceDataMart.Query(HUMAN_USER, null, null, null, null)));
        assertEquals(0, reader.callCount());

        var latestDay = assertInstanceOf(GetMaintenanceDataMart.Result.Success.class,
                useCase.execute(new GetMaintenanceDataMart.Query(HUMAN_MAINTENANCE, null, null, null, null)));
        assertEquals(DAY_09, latestDay.view().period());
        assertEquals(List.of(m1, m2), latestDay.view().items());

        var filtered = assertInstanceOf(GetMaintenanceDataMart.Result.Success.class,
                useCase.execute(new GetMaintenanceDataMart.Query(SERVICE_ADMIN, PeriodType.DAY, DAY_09, ZONE_B, VehicleType.SCOOTER)));
        assertEquals(List.of(m2), filtered.view().items());
    }

    @Test
    void operationsUseCaseEnforcesRolesAndFiltersByRouteTypeAndStrategy() {
        InMemoryOperationsMartReader reader = new InMemoryOperationsMartReader(NOW);
        OperationsMetrics op1 = new OperationsMetrics(
                ZONE_A, ZONE_B, VehicleType.BIKE, RelocationStrategy.THRESHOLD_RULE,
                2, 2, 0, 1.0, 4, 4, 1200, 600.0, 0, 0.0, 2, 1.0);
        OperationsMetrics op2 = new OperationsMetrics(
                ZONE_B, ZONE_A, VehicleType.SCOOTER, RelocationStrategy.PREDICTIVE_MODEL,
                3, 2, 1, 0.66, 6, 4, 2400, 1200.0, 300, 150.0, 1, 0.5);
        reader.addItem(PeriodType.DAY, DAY_09, op1).addItem(PeriodType.DAY, DAY_09, op2);

        var useCase = new GetOperationsDataMartUseCase(reader);

        assertInstanceOf(GetOperationsDataMart.Result.Forbidden.class,
                useCase.execute(new GetOperationsDataMart.Query(SERVICE_USER, null, null, null, null, null, null)));
        assertEquals(0, reader.callCount());

        var byStrategy = assertInstanceOf(GetOperationsDataMart.Result.Success.class,
                useCase.execute(new GetOperationsDataMart.Query(
                        HUMAN_MAINTENANCE, null, null, ZONE_B, ZONE_A, VehicleType.SCOOTER, RelocationStrategy.PREDICTIVE_MODEL)));
        assertEquals(PeriodType.DAY, byStrategy.view().periodType());
        assertEquals(DAY_09, byStrategy.view().period());
        assertEquals(List.of(op2), byStrategy.view().items());
    }

    @Test
    void ridesUseCaseEnforcesRolesAndFiltersByOdSlotAndVehicleType() {
        InMemoryRidesMartReader reader = new InMemoryRidesMartReader(NOW);
        RideMetrics r1 = new RideMetrics(
                ZONE_A, ZONE_B, VehicleType.BIKE, new TimeSlotLabel("06-10"), 4, 2400, 600.0, 10.0, 8.0, 2.0, 10.0, 2.5);
        RideMetrics r2 = new RideMetrics(
                ZONE_A, ZONE_B, VehicleType.SCOOTER, new TimeSlotLabel("10-14"), 2, 1200, 600.0, 10.0, null, null, 4.0, 2.0);
        reader.addItem(PeriodType.DAY, DAY_09, r1).addItem(PeriodType.DAY, DAY_09, r2);

        var useCase = new GetRidesDataMartUseCase(reader);

        assertInstanceOf(GetRidesDataMart.Result.Forbidden.class,
                useCase.execute(new GetRidesDataMart.Query(HUMAN_USER, null, null, null, null, null, null)));
        assertEquals(0, reader.callCount());

        var filtered = assertInstanceOf(GetRidesDataMart.Result.Success.class,
                useCase.execute(new GetRidesDataMart.Query(
                        SERVICE_MAINTENANCE, null, null, ZONE_A, ZONE_B, VehicleType.BIKE, new TimeSlotLabel("06-10"))));
        assertEquals(PeriodType.DAY, filtered.view().periodType());
        assertEquals(DAY_09, filtered.view().period());
        assertEquals(List.of(r1), filtered.view().items());
    }

    @Test
    void reservationsUseCaseEnforcesRolesAndFiltersByZoneAndVehicleType() {
        InMemoryReservationsMartReader reader = new InMemoryReservationsMartReader(NOW);
        ReservationMetrics res1 = new ReservationMetrics(
                ZONE_A, VehicleType.BIKE, 10, 7, 1, 2, 3, 0.2, 0.1, 0.3, 0.7, 150.0);
        ReservationMetrics res2 = new ReservationMetrics(
                ZONE_B, VehicleType.SCOOTER, 5, 2, 2, 1, 3, 0.2, 0.4, 0.6, 0.4, 200.0);
        reader.addItem(PeriodType.DAY, DAY_09, res1).addItem(PeriodType.DAY, DAY_09, res2);

        var useCase = new GetReservationsDataMartUseCase(reader);

        assertInstanceOf(GetReservationsDataMart.Result.Forbidden.class,
                useCase.execute(new GetReservationsDataMart.Query(HUMAN_USER, null, null, null, null)));
        assertEquals(0, reader.callCount());

        var filtered = assertInstanceOf(GetReservationsDataMart.Result.Success.class,
                useCase.execute(new GetReservationsDataMart.Query(HUMAN_ADMIN, null, null, ZONE_B, VehicleType.SCOOTER)));
        assertEquals(PeriodType.DAY, filtered.view().periodType());
        assertEquals(DAY_09, filtered.view().period());
        assertEquals(List.of(res2), filtered.view().items());
    }
}
