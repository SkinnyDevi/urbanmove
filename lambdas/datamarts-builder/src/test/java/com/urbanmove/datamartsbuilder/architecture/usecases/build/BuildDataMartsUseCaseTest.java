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
    void incrementalModeDeduplicatesWithinBatchAndAcrossRunsAndMaterializesMarts() {
        TrustedEvent e1 = purchaseEvent("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "veh-001");
        TrustedEvent e2 = reserveEvent("evt-2", Instant.parse("2026-11-09T08:01:00Z"), "veh-001", "res-001");
        TrustedEvent duplicateInBatch = purchaseEvent("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "veh-001");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-already");
        TrustedEvent alreadyProcessed = registerEvent("evt-already", Instant.parse("2026-11-09T07:59:00Z"));

        FakeTrustedEventSource source = new FakeTrustedEventSource(
                List.of(e2, duplicateInBatch, alreadyProcessed, e1));
        InMemoryStateStore stateStore = new InMemoryStateStore();
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                new NoopCuratedMartWriter(),
                new NoopAnalyticsMartStore(),
                stateStore,
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.IncrementalFromKeys(List.of("trusted/a.jsonl"), "corr-1"));

        assertEquals(4, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(2, result.duplicateEventsIgnored());
        assertTrue(result.martsWritten() > 0);
        assertEquals(List.of("evt-1", "evt-2"), processedStore.newlyClaimed);
        assertTrue(stateStore.vehicles.containsKey(new VehicleId("veh-001")));
    }

    @Test
    void rebuildModeDeduplicatesWithinBatchWithoutBlockingReplay() {
        TrustedEvent e1 = purchaseEvent("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "veh-001");
        TrustedEvent e1Dup = purchaseEvent("evt-1", Instant.parse("2026-11-09T08:00:00Z"), "veh-001");
        TrustedEvent e2 = reserveEvent("evt-2", Instant.parse("2026-11-09T08:01:00Z"), "veh-001", "res-001");

        InMemoryProcessedEventStore processedStore = new InMemoryProcessedEventStore();
        processedStore.seen.add("evt-1");
        processedStore.seen.add("evt-2");

        FakeTrustedEventSource source = new FakeTrustedEventSource(List.of(e2, e1Dup, e1));
        BuildDataMartsUseCase useCase = new BuildDataMartsUseCase(
                source,
                new NoopCuratedMartWriter(),
                new NoopAnalyticsMartStore(),
                new InMemoryStateStore(),
                processedStore,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        BuildDataMarts.Result result = useCase.execute(
                new BuildDataMarts.Command.RebuildFromPrefix("trusted/", "corr-2"));

        assertEquals(3, result.eventsRead());
        assertEquals(2, result.eventsProcessed());
        assertEquals(1, result.duplicateEventsIgnored());
        assertTrue(result.martsWritten() > 0);
        assertEquals(List.of(), processedStore.newlyClaimed);
    }

    private static TrustedEvent registerEvent(String eventId, Instant ts) {
        return event(eventId, ts, "UserRegistered", Map.of(
                "userId", "usr-001",
                "emailHash", "a".repeat(64),
                "fullNameHash", "b".repeat(64),
                "role", "user"));
    }

    private static TrustedEvent purchaseEvent(String eventId, Instant ts, String vehicleId) {
        return event(eventId, ts, "VehiclePurchased", Map.of(
                "vehicleId", vehicleId,
                "vehicleType", "BIKE",
                "initialZoneId", "zone-a"));
    }

    private static TrustedEvent reserveEvent(String eventId, Instant ts, String vehicleId, String resId) {
        return event(eventId, ts, "VehicleReserved", Map.of(
                "reservationId", resId,
                "vehicleId", vehicleId,
                "vehicleType", "BIKE",
                "userId", "usr-001",
                "zoneId", "zone-a",
                "expiresAt", ts.plusSeconds(900).toString()));
    }

    private static TrustedEvent event(String eventId, Instant ts, String eventType, Map<String, Object> payload) {
        return new TrustedEvent(
                new EventEnvelope(eventId, ts, "urbanmove.test", eventType, "1.0.0", "corr-" + eventId),
                ts,
                false,
                payload);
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
