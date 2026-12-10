package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BuildDataMartsUseCaseTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void incrementalModeDeduplicatesWithinBatchAndAcrossRuns() {
        TrustedEvent e1 = event("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "VehiclePurchased");
        TrustedEvent e2 = event("evt-2", Instant.parse("2026-11-09T08:01:00Z"), "VehicleReserved");
        TrustedEvent duplicateInBatch = event("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "VehiclePurchased");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-already");
        TrustedEvent alreadyProcessed = event("evt-already", Instant.parse("2026-11-09T07:59:00Z"), "UserRegistered");

        FakeTrustedEventSource source = new FakeTrustedEventSource(
                List.of(e2, duplicateInBatch, alreadyProcessed, e1));
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                new NoopCuratedMartWriter(),
                new NoopAnalyticsMartStore(),
                new NoopBuilderStateStore(),
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/a.jsonl"), "corr-1"));

        assertEquals(4, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(2, result.duplicateEventsIgnored());
        assertEquals(List.of("evt-1", "evt-2"), processedStore.newlyClaimed);
    }

    @Test
    void rebuildModeDeduplicatesWithinBatchWithoutBlockingReplay() {
        TrustedEvent e1 = event("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "VehiclePurchased");
        TrustedEvent e1Dup = event("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "VehiclePurchased");
        TrustedEvent e2 = event("evt-2", Instant.parse("2026-11-09T08:01:00Z"), "VehicleReserved");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-1");
        processedStore.seen.add("evt-2");

        FakeTrustedEventSource source = new FakeTrustedEventSource(List.of(e2, e1Dup, e1));
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                new NoopCuratedMartWriter(),
                new NoopAnalyticsMartStore(),
                new NoopBuilderStateStore(),
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.RebuildFromPrefix("trusted/", "corr-2"));

        assertEquals(3, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(1, result.duplicateEventsIgnored());
        assertEquals(List.of(), processedStore.newlyClaimed);
    }

    private static TrustedEvent event(String eventId, Instant ts, String eventType) {
        return new TrustedEvent(
                new EventEnvelope(eventId, ts, "urbanmove.test", eventType, "1.0.0", "corr-" + eventId),
                ts,
                false,
                Map.of());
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

    private static final class NoopCuratedMartWriter implements CuratedMartWriter {
        @Override public void writeDemand(DemandMart mart) {}
        @Override public void writeFleet(FleetMart mart) {}
        @Override public void writeMaintenance(MaintenanceMart mart) {}
        @Override public void writeOperations(OperationsMart mart) {}
        @Override public void writeRides(RidesMart mart) {}
        @Override public void writeReservations(ReservationsMart mart) {}
        @Override public void writeUsers(UsersMart mart) {}
    }

    private static final class NoopAnalyticsMartStore implements AnalyticsMartStore {
        @Override public void saveDemand(DemandMart mart) {}
        @Override public void saveFleet(FleetMart mart) {}
        @Override public void saveMaintenance(MaintenanceMart mart) {}
        @Override public void saveOperations(OperationsMart mart) {}
        @Override public void saveRides(RidesMart mart) {}
        @Override public void saveReservations(ReservationsMart mart) {}
        @Override public void saveUsers(UsersMart mart) {}
        @Override public void saveSummary(SummarySnapshot snapshot) {}
        @Override public void saveLatestPeriod(PeriodKey periodKey) {}
    }

    private static final class NoopBuilderStateStore implements BuilderStateStore {
        @Override public Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId) { return new Lookup.NotFound<>(); }
        @Override public void saveVehicle(VehicleTracker tracker) {}
        @Override public Lookup<ReservationRecord> loadReservation(String reservationId) { return new Lookup.NotFound<>(); }
        @Override public void saveReservation(ReservationRecord reservation) {}
        @Override public Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId) { return new Lookup.NotFound<>(); }
        @Override public void saveRelocationOrder(RelocationOrderRecord order) {}
        @Override public Lookup<UserRoleState> loadUserRole(UserId userId) { return new Lookup.NotFound<>(); }
        @Override public void saveUserRole(UserRoleState userRoleState) {}
    }
}
