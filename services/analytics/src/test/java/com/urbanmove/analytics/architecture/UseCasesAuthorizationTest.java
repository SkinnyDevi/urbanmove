package com.urbanmove.analytics.architecture;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.RoleSet;
import com.urbanmove.analytics.architecture.model.access.ServiceId;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandThresholds;
import com.urbanmove.analytics.architecture.model.demand.DemandView;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;
import com.urbanmove.analytics.architecture.model.rides.RidesView;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersPage;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.architecture.ports.in.demand.GetDemandDataMart;
import com.urbanmove.analytics.architecture.ports.in.fleet.GetFleetDataMart;
import com.urbanmove.analytics.architecture.ports.in.maintenance.GetMaintenanceDataMart;
import com.urbanmove.analytics.architecture.ports.in.operations.GetOperationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.reservations.GetReservationsDataMart;
import com.urbanmove.analytics.architecture.ports.in.rides.GetRidesDataMart;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.users.GetUsersDataMart;
import com.urbanmove.analytics.architecture.ports.out.Lookup;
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

final class UseCasesAuthorizationTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final Caller USER = new Caller.Human(new UserId("usr-1"), RoleSet.of(Role.USER));
    private static final Caller MAINTENANCE =
            new Caller.Human(new UserId("usr-2"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller ADMIN = new Caller.Human(new UserId("usr-3"), RoleSet.of(Role.ADMIN));
    private static final Caller SERVICE_ADMIN =
            new Caller.Service(new ServiceId("svc-dashboard"), RoleSet.of(Role.ADMIN));

    @Test
    void summaryAllowsMaintenanceAndAdminAndReturnsEmptyOnNotFound() {
        var useCase = new GetAnalyticsSummaryUseCase((type, period) -> new Lookup.NotFound<>(), FIXED_CLOCK);

        assertInstanceOf(
                GetAnalyticsSummary.Result.Forbidden.class,
                useCase.execute(new GetAnalyticsSummary.Query(USER, PeriodType.DAY, new PeriodId("2026-11-09"))));

        var maintenanceResult = useCase.execute(
                new GetAnalyticsSummary.Query(MAINTENANCE, PeriodType.DAY, new PeriodId("2026-11-09")));
        var success = assertInstanceOf(GetAnalyticsSummary.Result.Success.class, maintenanceResult);
        assertEquals(PeriodType.DAY, success.summary().periodType());
        assertEquals(new PeriodId("2026-11-09"), success.summary().period());
        assertEquals(NOW, success.summary().generatedAt());

        assertInstanceOf(
                GetAnalyticsSummary.Result.Success.class,
                useCase.execute(new GetAnalyticsSummary.Query(ADMIN, null, null)));
    }

    @Test
    void usersDataMartAllowsOnlyAdmin() {
        var useCase = new GetUsersDataMartUseCase((type, period, sortBy, limit, cursor) ->
                new UsersPage(type, PeriodId.ALL, NOW, UsersSummary.ZERO, List.of(), null));

        assertInstanceOf(
                GetUsersDataMart.Result.Forbidden.class,
                useCase.execute(new GetUsersDataMart.Query(
                        USER, PeriodType.DAY, null, UserSortField.RIDES_COUNT, 50, null)));
        assertInstanceOf(
                GetUsersDataMart.Result.Forbidden.class,
                useCase.execute(new GetUsersDataMart.Query(
                        MAINTENANCE, PeriodType.DAY, null, UserSortField.RIDES_COUNT, 50, null)));
        assertInstanceOf(
                GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(
                        ADMIN, PeriodType.DAY, null, UserSortField.RIDES_COUNT, 50, null)));
        assertInstanceOf(
                GetUsersDataMart.Result.Success.class,
                useCase.execute(new GetUsersDataMart.Query(
                        SERVICE_ADMIN, PeriodType.DAY, null, UserSortField.RIDES_COUNT, 50, null)));
    }

    @Test
    void operationalMartsAllowMaintenanceAndAdminButRejectUser() {
        var demand = new GetDemandDataMartUseCase((grain, zone, type, range, hotspots) ->
                new DemandView(grain, NOW, DemandThresholds.DEFAULT, List.of()));
        var fleet = new GetFleetDataMartUseCase((zone, type) -> new FleetView(NOW, NOW, List.of()));
        var maintenance = new GetMaintenanceDataMartUseCase((type, period, zone, vType) ->
                new MaintenanceView(type, PeriodId.ALL, NOW, List.of()));
        var operations = new GetOperationsDataMartUseCase((type, period, src, dst, vType, strategy) ->
                new OperationsView(type, PeriodId.ALL, NOW, List.of()));
        var rides = new GetRidesDataMartUseCase((type, period, origin, dest, vType, slot) ->
                new RidesView(type, PeriodId.ALL, NOW, List.of()));
        var reservations = new GetReservationsDataMartUseCase((type, period, zone, vType) ->
                new ReservationsView(type, PeriodId.ALL, NOW, List.of()));

        assertInstanceOf(GetDemandDataMart.Result.Forbidden.class, demand.execute(
                new GetDemandDataMart.Query(USER, DemandGrain.ZONE_HOUR, null, null, InstantRange.UNBOUNDED, false)));
        assertInstanceOf(GetDemandDataMart.Result.Success.class, demand.execute(
                new GetDemandDataMart.Query(MAINTENANCE, DemandGrain.ZONE_HOUR, null, null, InstantRange.UNBOUNDED, false)));

        assertInstanceOf(GetFleetDataMart.Result.Forbidden.class, fleet.execute(
                new GetFleetDataMart.Query(USER, null, null)));
        assertInstanceOf(GetFleetDataMart.Result.Success.class, fleet.execute(
                new GetFleetDataMart.Query(ADMIN, null, null)));

        assertInstanceOf(GetMaintenanceDataMart.Result.Forbidden.class, maintenance.execute(
                new GetMaintenanceDataMart.Query(USER, PeriodType.DAY, null, null, null)));
        assertInstanceOf(GetMaintenanceDataMart.Result.Success.class, maintenance.execute(
                new GetMaintenanceDataMart.Query(MAINTENANCE, PeriodType.DAY, null, null, null)));

        assertInstanceOf(GetOperationsDataMart.Result.Forbidden.class, operations.execute(
                new GetOperationsDataMart.Query(USER, PeriodType.DAY, null, null, null, null, null)));
        assertInstanceOf(GetOperationsDataMart.Result.Success.class, operations.execute(
                new GetOperationsDataMart.Query(ADMIN, PeriodType.DAY, null, null, null, null, null)));

        assertInstanceOf(GetRidesDataMart.Result.Forbidden.class, rides.execute(
                new GetRidesDataMart.Query(USER, PeriodType.DAY, null, null, null, null, null)));
        assertInstanceOf(GetRidesDataMart.Result.Success.class, rides.execute(
                new GetRidesDataMart.Query(MAINTENANCE, PeriodType.DAY, null, null, null, null, null)));

        assertInstanceOf(GetReservationsDataMart.Result.Forbidden.class, reservations.execute(
                new GetReservationsDataMart.Query(USER, PeriodType.DAY, null, null, null)));
        assertInstanceOf(GetReservationsDataMart.Result.Success.class, reservations.execute(
                new GetReservationsDataMart.Query(ADMIN, PeriodType.DAY, null, null, null)));
    }
}
