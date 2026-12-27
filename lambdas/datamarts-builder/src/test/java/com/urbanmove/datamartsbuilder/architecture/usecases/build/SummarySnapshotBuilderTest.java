package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class SummarySnapshotBuilderTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void emptyInputsProduceZeroedAllPeriodSummaryWithoutDivisionByZero() {
        List<SummarySnapshot> snapshots = new SummarySnapshotBuilder().buildAll(
                new FleetMart(GENERATED, GENERATED, List.of()),
                new DemandMart(DemandMart.DemandGrain.ZONE_HOUR_TYPE, GENERATED, DemandMart.DemandThresholds.DEFAULT, List.of()),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                GENERATED);

        assertEquals(1, snapshots.size());
        SummarySnapshot all = snapshots.getFirst();
        assertEquals(PeriodKey.all(), all.periodKey());
        assertEquals(SummarySnapshot.FleetSummary.ZERO, all.fleet());
        assertEquals(SummarySnapshot.UsersSummary.ZERO, all.users());
        assertEquals(SummarySnapshot.ReservationsSummary.ZERO, all.reservations());
        assertEquals(SummarySnapshot.RidesSummary.ZERO, all.rides());
        assertEquals(SummarySnapshot.MaintenanceSummary.ZERO, all.maintenance());
        assertEquals(SummarySnapshot.OperationsSummary.ZERO, all.operations());
        assertEquals(SummarySnapshot.DemandSummary.ZERO, all.demand());
    }

    @Test
    void filtersDemandHotspotsAndSignalsByPeriodAndCombinesAllSevenMarts() {
        FleetMart fleet = new FleetMart(GENERATED, GENERATED, List.of(
                new FleetMart.FleetStateBreakdown(new ZoneId("zone-a"), VehicleType.BIKE, 4, 1, 2, 1, 1, 0, 0, 0, 1, 10, 9)));

        DemandMart demand = new DemandMart(
                DemandMart.DemandGrain.ZONE_HOUR_TYPE,
                GENERATED,
                DemandMart.DemandThresholds.DEFAULT,
                List.of(
                        new DemandMart.DemandSlot(
                                Instant.parse("2026-11-08T10:00:00Z"),
                                Instant.parse("2026-11-08T11:00:00Z"),
                                new ZoneId("zone-a"),
                                VehicleType.BIKE,
                                1,
                                12,
                                10,
                                2,
                                true,
                                DemandMart.BalanceStatus.DEFICIT,
                                2,
                                0),
                        new DemandMart.DemandSlot(
                                Instant.parse("2026-11-09T10:00:00Z"),
                                Instant.parse("2026-11-09T11:00:00Z"),
                                new ZoneId("zone-a"),
                                VehicleType.BIKE,
                                5,
                                4,
                                3,
                                1,
                                false,
                                DemandMart.BalanceStatus.BALANCED,
                                0,
                                0)));

        PeriodKey day09 = new PeriodKey(PeriodType.DAY, "2026-11-09");
        List<UsersMart> users = List.of(
                new UsersMart(day09, GENERATED, new UsersMart.UsersSummary(3, 2, 4, 1, 0), List.of()));
        List<ReservationsMart> reservations = List.of(
                new ReservationsMart(day09, GENERATED, List.of(
                        new ReservationsMart.ReservationMetrics(
                                new ZoneId("zone-a"), VehicleType.BIKE, 10, 7, 1, 2, 3, 0.2, 0.1, 0.3, 0.7, 120.0))));
        List<RidesMart> rides = List.of(
                new RidesMart(day09, GENERATED, List.of(
                        new RidesMart.RideMetrics(
                                new ZoneId("zone-a"), new ZoneId("zone-b"), VehicleType.BIKE, "10-14",
                                2, 1200, 600.0, 10.0, 5.0, 2.5, 6.0, 3.0))));
        List<MaintenanceMart> maintenance = List.of(
                new MaintenanceMart(day09, GENERATED, List.of(
                        new MaintenanceMart.MaintenanceMetrics(
                                new ZoneId("zone-a"), VehicleType.BIKE, 1, 1, 2,
                                MaintenanceMart.WithdrawalsByReason.ZERO, 2,
                                MaintenanceMart.CompletedByWork.ZERO, 7200, 3600.0, 1.0))));
        List<OperationsMart> operations = List.of(
                new OperationsMart(day09, GENERATED, List.of(
                        new OperationsMart.OperationsMetrics(
                                new ZoneId("zone-b"), new ZoneId("zone-a"), VehicleType.BIKE,
                                com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy.THRESHOLD_RULE,
                                3, 2, 1, 0.66, 6, 4, 3600, 1800.0, 600, 300.0, 1, 0.5))));

        List<SummarySnapshot> snapshots = new SummarySnapshotBuilder().buildAll(
                fleet, demand, users, reservations, rides, maintenance, operations, GENERATED);

        SummarySnapshot daySummary = snapshots.stream()
                .filter(s -> s.periodKey().equals(day09))
                .findFirst()
                .orElseThrow();

        assertEquals(10, daySummary.fleet().totalVehicles());
        assertEquals(2, daySummary.users().activeUsersCount());
        assertEquals(0.2, daySummary.reservations().expirationRate());
        assertEquals(10.0, daySummary.rides().avgDurationMinutes());
        assertEquals(1.0, daySummary.maintenance().mttrHours());
        assertEquals(300.0, daySummary.operations().avgDelaySeconds());
        assertEquals(0, daySummary.demand().activeHotspotsCount());
        assertEquals(4, daySummary.demand().totalDemandSignals());

        SummarySnapshot allSummary = snapshots.stream()
                .filter(s -> s.periodKey().equals(PeriodKey.all()))
                .findFirst()
                .orElseThrow();
        assertEquals(1, allSummary.demand().activeHotspotsCount());
        assertEquals(16, allSummary.demand().totalDemandSignals());
    }
}
