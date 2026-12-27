package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BuildDataMartsUseCaseTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void incrementalModeDeduplicatesWithinBatchAndAcrossRunsAndReportsExactMartsWritten() {
        TrustedEvent e1 = TestEvents.vehiclePurchased("evt-1", "2026-11-09T08:00:00Z", "veh-001", "BIKE", "zone-a");
        TrustedEvent e2 = TestEvents.vehicleReserved("evt-2", "2026-11-09T08:01:00Z", "res-001", "veh-001", "BIKE", "usr-001", "zone-a");
        TrustedEvent duplicateInBatch = TestEvents.vehiclePurchased("evt-1", "2026-11-09T08:00:00Z", "veh-001", "BIKE", "zone-a");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-already");
        TrustedEvent alreadyProcessed = TestEvents.userRegistered("evt-already", "2026-11-09T07:59:00Z", "usr-001", "user");

        FakeTrustedEventSource source = new FakeTrustedEventSource(
                List.of(e2, duplicateInBatch, alreadyProcessed, e1));
        InMemoryStateStore stateStore = new InMemoryStateStore();
        RecordingCuratedMartWriter curatedWriter = new RecordingCuratedMartWriter();
        RecordingAnalyticsMartStore martStore = new RecordingAnalyticsMartStore();

        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                curatedWriter,
                martStore,
                stateStore,
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/a.jsonl"), "corr-1"));

        assertEquals(4, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(2, result.duplicateEventsIgnored());
        // 2 demand + 1 fleet + 4 reservations (DAY, WEEK, MONTH, ALL) + 4 users (DAY, WEEK, MONTH, ALL) = 11
        assertEquals(11, result.martsWritten());
        assertEquals(curatedWriter.writeCount, result.martsWritten());
        assertEquals(martStore.martSaveCount, result.martsWritten());
        assertEquals(List.of("evt-1", "evt-2"), processedStore.newlyClaimed);
        assertTrue(stateStore.vehicles.containsKey(new VehicleId("veh-001")));
        assertTrue(stateStore.reservations.containsKey("res-001"));
    }

    @Test
    void rebuildModeDeduplicatesWithinBatchWithoutBlockingReplayAndTracksLatestPeriods() {
        TrustedEvent e1 = TestEvents.vehiclePurchased("evt-1", "2026-11-08T08:00:00Z", "veh-001", "BIKE", "zone-a");
        TrustedEvent e1Dup = TestEvents.vehiclePurchased("evt-1", "2026-11-08T08:00:00Z", "veh-001", "BIKE", "zone-a");
        TrustedEvent e2 = TestEvents.vehicleReserved("evt-2", "2026-11-09T08:01:00Z", "res-001", "veh-001", "BIKE", "usr-001", "zone-a");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-1");
        processedStore.seen.add("evt-2");

        RecordingCuratedMartWriter curatedWriter = new RecordingCuratedMartWriter();
        RecordingAnalyticsMartStore martStore = new RecordingAnalyticsMartStore();

        FakeTrustedEventSource source = new FakeTrustedEventSource(List.of(e2, e1Dup, e1));
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                curatedWriter,
                martStore,
                new InMemoryStateStore(),
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.RebuildFromPrefix("trusted/", "corr-2"));

        assertEquals(3, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(1, result.duplicateEventsIgnored());
        assertEquals(curatedWriter.writeCount, result.martsWritten());
        assertEquals(List.of(), processedStore.newlyClaimed);
        assertEquals(new PeriodKey(PeriodType.DAY, "2026-11-09"), martStore.latestByType.get(PeriodType.DAY));
        assertEquals(PeriodKey.all(), martStore.latestByType.get(PeriodType.ALL));
    }

    @Test
    void emptyOrAllDuplicateBatchWritesNothing() {
        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-1");

        RecordingCuratedMartWriter curatedWriter = new RecordingCuratedMartWriter();
        RecordingAnalyticsMartStore martStore = new RecordingAnalyticsMartStore();

        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                new FakeTrustedEventSource(List.of(
                        TestEvents.vehiclePurchased("evt-1", "2026-11-09T08:00:00Z", "veh-001", "BIKE", "zone-a"))),
                curatedWriter,
                martStore,
                new InMemoryStateStore(),
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/a.jsonl"), "corr-empty"));

        assertEquals(new BuildDataMarts.Result(1, 0, 1, 0), result);
        assertEquals(0, curatedWriter.writeCount);
        assertEquals(0, martStore.martSaveCount);
        assertEquals(0, martStore.summarySaveCount);
    }

    @Test
    void incrementalModeLoadsAndUpdatesAuxiliaryStateAcrossBatches() {
        InMemoryStateStore stateStore = new InMemoryStateStore();
        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        RecordingCuratedMartWriter curatedWriter = new RecordingCuratedMartWriter();
        RecordingAnalyticsMartStore martStore = new RecordingAnalyticsMartStore();

        // Batch 1: purchase + reserve + relocation created + user registered
        List<TrustedEvent> batch1 = List.of(
                TestEvents.userRegistered("b1-u", "2026-11-09T07:50:00Z", "usr-1", "admin"),
                TestEvents.vehiclePurchased("b1-p", "2026-11-09T07:55:00Z", "veh-1", "BIKE", "zone-a"),
                TestEvents.vehicleReserved("b1-r", "2026-11-09T08:00:00Z", "res-1", "veh-1", "BIKE", "usr-1", "zone-a"),
                TestEvents.relocationCreated("b1-o", "2026-11-09T08:05:00Z", "rel-1", "zone-b", "zone-a", "BIKE", 2, "PREDICTIVE_MODEL"));

        BuildDataMartsUseCase batch1UseCase = new BuildDataMartsUseCase(
                new FakeTrustedEventSource(batch1),
                curatedWriter,
                martStore,
                stateStore,
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        batch1UseCase.execute(new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/b1.jsonl"), "corr-b1"));

        // Batch 2: ride started from res-1 + relocation completed for rel-1
        List<TrustedEvent> batch2 = List.of(
                TestEvents.rideStarted("b2-s", "2026-11-09T08:10:00Z", "ride-1", "veh-1", "BIKE", "usr-1", "res-1", "zone-a", "2026-11-09T08:10:00Z"),
                TestEvents.relocationCompleted("b2-o", "2026-11-09T08:20:00Z", "rel-1", "zone-b", "zone-a", "BIKE",
                        List.of("veh-1"), "2026-11-09T08:05:00Z", "2026-11-09T08:20:00Z", 0));

        BuildDataMartsUseCase batch2UseCase = new BuildDataMartsUseCase(
                new FakeTrustedEventSource(batch2),
                curatedWriter,
                martStore,
                stateStore,
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        BuildDataMarts.Result res2 = batch2UseCase.execute(
                new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/b2.jsonl"), "corr-b2"));

        assertEquals(2, res2.eventsProcessed());
        assertEquals(VehicleState.IN_USE, stateStore.vehicles.get(new VehicleId("veh-1")).state());
        assertEquals(1, martStore.lastReservations.items().getFirst().convertedCount());
        assertEquals(600.0, martStore.lastReservations.items().getFirst().avgReservationLeadSeconds());
        assertEquals(
                com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy.PREDICTIVE_MODEL,
                martStore.lastOperations.items().getFirst().strategy());
        assertEquals(
                com.urbanmove.datamartsbuilder.architecture.model.common.UserRole.ADMIN,
                martStore.lastUsers.items().getFirst().role());
    }

    private static final class FakeTrustedEventSource implements TrustedEventSource {
        private final List<TrustedEvent> events;

        FakeTrustedEventSource(List<TrustedEvent> events) {
            this.events = events;
        }

        @Override
        public List<TrustedEvent> readByKeys(List<String> keys) {
            return events;
        }

        @Override
        public List<TrustedEvent> readByPrefix(String prefix) {
            return events;
        }
    }

    private static final class InMemoryProcessedEventStore implements ProcessedEventStore {
        final Set<String> seen = new HashSet<>();
        final List<String> newlyClaimed = new ArrayList<>();

        @Override
        public boolean markIfNew(String eventId, String correlationId, Instant processedAt) {
            if (!seen.add(eventId)) {
                return false;
            }
            newlyClaimed.add(eventId);
            return true;
        }
    }

    private static final class RecordingCuratedMartWriter implements CuratedMartWriter {
        int writeCount;

        @Override public void writeDemand(DemandMart mart) { writeCount++; }
        @Override public void writeFleet(FleetMart mart) { writeCount++; }
        @Override public void writeMaintenance(MaintenanceMart mart) { writeCount++; }
        @Override public void writeOperations(OperationsMart mart) { writeCount++; }
        @Override public void writeRides(RidesMart mart) { writeCount++; }
        @Override public void writeReservations(ReservationsMart mart) { writeCount++; }
        @Override public void writeUsers(UsersMart mart) { writeCount++; }
    }

    private static final class RecordingAnalyticsMartStore implements AnalyticsMartStore {
        int martSaveCount;
        int summarySaveCount;
        final Map<PeriodType, PeriodKey> latestByType = new EnumMap<>(PeriodType.class);
        ReservationsMart lastReservations;
        OperationsMart lastOperations;
        UsersMart lastUsers;

        @Override public void saveDemand(DemandMart mart) { martSaveCount++; }
        @Override public void saveFleet(FleetMart mart) { martSaveCount++; }
        @Override public void saveMaintenance(MaintenanceMart mart) { martSaveCount++; }
        @Override public void saveOperations(OperationsMart mart) {
            martSaveCount++;
            lastOperations = mart;
        }
        @Override public void saveRides(RidesMart mart) { martSaveCount++; }
        @Override public void saveReservations(ReservationsMart mart) {
            martSaveCount++;
            lastReservations = mart;
        }
        @Override public void saveUsers(UsersMart mart) {
            martSaveCount++;
            lastUsers = mart;
        }
        @Override public void saveSummary(SummarySnapshot snapshot) { summarySaveCount++; }
        @Override public void saveLatestPeriod(PeriodKey periodKey) {
            latestByType.put(periodKey.periodType(), periodKey);
        }
    }

    private static final class InMemoryStateStore implements BuilderStateStore {
        final Map<VehicleId, VehicleTracker> vehicles = new HashMap<>();
        final Map<String, ReservationRecord> reservations = new HashMap<>();
        final Map<String, RelocationOrderRecord> orders = new HashMap<>();
        final Map<UserId, UserRoleState> userRoles = new HashMap<>();

        @Override public Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId) {
            var v = vehicles.get(vehicleId);
            return v == null ? new Lookup.NotFound<>() : new Lookup.Found<>(v);
        }
        @Override public void saveVehicle(VehicleTracker tracker) { vehicles.put(tracker.vehicleId(), tracker); }
        @Override public Lookup<ReservationRecord> loadReservation(String reservationId) {
            var r = reservations.get(reservationId);
            return r == null ? new Lookup.NotFound<>() : new Lookup.Found<>(r);
        }
        @Override public void saveReservation(ReservationRecord reservation) { reservations.put(reservation.reservationId(), reservation); }
        @Override public Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId) {
            var o = orders.get(relocationOrderId);
            return o == null ? new Lookup.NotFound<>() : new Lookup.Found<>(o);
        }
        @Override public void saveRelocationOrder(RelocationOrderRecord order) { orders.put(order.relocationOrderId(), order); }
        @Override public Lookup<UserRoleState> loadUserRole(UserId userId) {
            var u = userRoles.get(userId);
            return u == null ? new Lookup.NotFound<>() : new Lookup.Found<>(u);
        }
        @Override public void saveUserRole(UserRoleState userRoleState) { userRoles.put(userRoleState.userId(), userRoleState); }
    }
}
