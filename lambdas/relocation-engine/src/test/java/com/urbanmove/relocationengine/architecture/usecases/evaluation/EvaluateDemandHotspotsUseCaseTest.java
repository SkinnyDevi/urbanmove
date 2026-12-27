package com.urbanmove.relocationengine.architecture.usecases.evaluation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandThresholds;
import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.model.relocation.EvaluationSummary;
import com.urbanmove.relocationengine.architecture.ports.in.evaluation.EvaluateDemandHotspots;
import com.urbanmove.relocationengine.architecture.ports.out.demand.DemandMartReader;
import com.urbanmove.relocationengine.architecture.ports.out.events.HotspotEventPublisher;
import com.urbanmove.relocationengine.architecture.ports.out.idempotency.EmittedHotspotStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for {@link EvaluateDemandHotspotsUseCase} using pure in-memory port fakes. */
final class EvaluateDemandHotspotsUseCaseTest {

    private static final Instant HOUR_START = Instant.parse("2026-11-16T07:00:00.000Z");
    private static final Instant FIXED_NOW = Instant.parse("2026-11-16T08:05:00.000Z");
    private static final TimeSlot WINDOW = TimeSlot.hourlyWindow(HOUR_START);

    @Test
    void scheduledRunUsesLatestSnapshotAndPublishesExpectedEnvelope() {
        DemandSnapshot snapshot = new DemandSnapshot(
                WINDOW,
                DemandThresholds.DEFAULT,
                List.of(
                        slot("tafira", VehicleType.SCOOTER, 2, 14),
                        slot("las-canteras", VehicleType.SCOOTER, 10, 2)),
                WINDOW.end());
        FakeDemandMartReader martReader = new FakeDemandMartReader(snapshot);
        FakeEmittedHotspotStore emittedStore = new FakeEmittedHotspotStore();
        RecordingEventPublisher publisher = new RecordingEventPublisher();
        EvaluateDemandHotspotsUseCase useCase = buildUseCase(martReader, emittedStore, publisher);

        EvaluateDemandHotspots.Result result = useCase.execute(
                new EvaluateDemandHotspots.Command(null, false, "corr-scheduled"));

        assertEquals(1, martReader.findLatestCalls);
        assertEquals(0, martReader.findByHourCalls);
        assertEquals(1, publisher.publishedEvents.size());
        assertEquals(1, emittedStore.claimCalls);

        DemandHotspotEvent published = publisher.publishedEvents.getFirst();
        assertEquals("evt-1", published.eventId());
        assertEquals(FIXED_NOW, published.timestamp());
        assertEquals("urbanmove.relocation-engine", published.source());
        assertEquals("DemandHotspotDetected", published.eventType());
        assertEquals("1.0.0", published.schemaVersion());
        assertEquals("corr-scheduled", published.correlationId());
        assertEquals(5, published.proposal().suggestedQuantity());

        EvaluationSummary summary = result.summary();
        assertEquals(WINDOW, summary.evaluatedWindow());
        assertEquals(RelocationStrategyType.THRESHOLD_RULE, summary.strategy());
        assertEquals(2, summary.slotsEvaluated());
        assertEquals(1, summary.hotspotsDetected());
        assertEquals(1, summary.proposalsPublished());
        assertEquals(0, summary.duplicatesSkipped());
        assertEquals(0, summary.skippedWithoutSurplus());
        assertTrue(result.skippedWithoutSurplus().isEmpty());
    }

    @Test
    void manualRunQueriesRequestedHourStart() {
        DemandSnapshot snapshot = new DemandSnapshot(WINDOW, DemandThresholds.DEFAULT, List.of(), WINDOW.end());
        FakeDemandMartReader martReader = new FakeDemandMartReader(snapshot);
        EvaluateDemandHotspotsUseCase useCase = buildUseCase(
                martReader, new FakeEmittedHotspotStore(), new RecordingEventPublisher());

        EvaluateDemandHotspots.Result result = useCase.execute(
                new EvaluateDemandHotspots.Command(HOUR_START, false, "corr-manual"));

        assertEquals(0, martReader.findLatestCalls);
        assertEquals(1, martReader.findByHourCalls);
        assertEquals(HOUR_START, martReader.lastRequestedHour);
        assertEquals(WINDOW, result.summary().evaluatedWindow());
        assertEquals(0, result.summary().slotsEvaluated());
    }

    @Test
    void returnsEmptySummaryWhenNoSnapshotExists() {
        FakeDemandMartReader martReader = new FakeDemandMartReader(null);
        RecordingEventPublisher publisher = new RecordingEventPublisher();
        EvaluateDemandHotspotsUseCase useCase = buildUseCase(
                martReader, new FakeEmittedHotspotStore(), publisher);

        EvaluateDemandHotspots.Result result = useCase.execute(
                new EvaluateDemandHotspots.Command(null, false, "corr-missing"));

        assertNull(result.summary().evaluatedWindow());
        assertEquals(RelocationStrategyType.THRESHOLD_RULE, result.summary().strategy());
        assertEquals(0, result.summary().hotspotsDetected());
        assertEquals(0, result.summary().proposalsPublished());
        assertTrue(result.skippedWithoutSurplus().isEmpty());
        assertTrue(publisher.publishedEvents.isEmpty());
    }

    @Test
    void skipsAlreadyClaimedHotspotUnlessForceRepublishIsTrue() {
        DemandSnapshot snapshot = new DemandSnapshot(
                WINDOW,
                DemandThresholds.DEFAULT,
                List.of(
                        slot("tafira", VehicleType.SCOOTER, 2, 14),
                        slot("las-canteras", VehicleType.SCOOTER, 10, 2)),
                WINDOW.end());
        FakeDemandMartReader martReader = new FakeDemandMartReader(snapshot);
        FakeEmittedHotspotStore emittedStore = new FakeEmittedHotspotStore();
        RecordingEventPublisher publisher = new RecordingEventPublisher();
        EvaluateDemandHotspotsUseCase useCase = buildUseCase(martReader, emittedStore, publisher);

        EvaluateDemandHotspots.Result firstRun = useCase.execute(
                new EvaluateDemandHotspots.Command(HOUR_START, false, "corr-1"));
        EvaluateDemandHotspots.Result duplicateRun = useCase.execute(
                new EvaluateDemandHotspots.Command(HOUR_START, false, "corr-2"));
        EvaluateDemandHotspots.Result forcedRun = useCase.execute(
                new EvaluateDemandHotspots.Command(HOUR_START, true, "corr-3"));

        assertEquals(1, firstRun.summary().proposalsPublished());
        assertEquals(0, duplicateRun.summary().proposalsPublished());
        assertEquals(1, duplicateRun.summary().duplicatesSkipped());
        assertEquals(1, forcedRun.summary().proposalsPublished());
        assertEquals(0, forcedRun.summary().duplicatesSkipped());
        assertEquals(2, emittedStore.claimCalls);
        assertEquals(2, publisher.publishedEvents.size());
    }

    @Test
    void reportsHotspotsSkippedWithoutEligibleSurplus() {
        DemandSlot unservedHotspot = slot("tafira", VehicleType.SCOOTER, 1, 15);
        DemandSnapshot snapshot = new DemandSnapshot(
                WINDOW,
                DemandThresholds.DEFAULT,
                List.of(unservedHotspot, slot("centro", VehicleType.SCOOTER, 4, 2)),
                WINDOW.end());
        RecordingEventPublisher publisher = new RecordingEventPublisher();
        EvaluateDemandHotspotsUseCase useCase = buildUseCase(
                new FakeDemandMartReader(snapshot), new FakeEmittedHotspotStore(), publisher);

        EvaluateDemandHotspots.Result result = useCase.execute(
                new EvaluateDemandHotspots.Command(HOUR_START, false, "corr-no-surplus"));

        assertEquals(1, result.summary().hotspotsDetected());
        assertEquals(0, result.summary().proposalsPublished());
        assertEquals(1, result.summary().skippedWithoutSurplus());
        assertEquals(List.of(unservedHotspot), result.skippedWithoutSurplus());
        assertTrue(publisher.publishedEvents.isEmpty());
    }

    private static EvaluateDemandHotspotsUseCase buildUseCase(
            DemandMartReader martReader,
            EmittedHotspotStore emittedStore,
            HotspotEventPublisher publisher) {
        AtomicInteger sequence = new AtomicInteger(0);
        return new EvaluateDemandHotspotsUseCase(
                martReader,
                new ThresholdRuleRelocationStrategy(),
                emittedStore,
                publisher,
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC),
                () -> "evt-" + sequence.incrementAndGet());
    }

    private static DemandSlot slot(String zoneId, VehicleType vehicleType, int availableAtEnd, int demandSignals) {
        return new DemandSlot(
                WINDOW,
                new ZoneId(zoneId),
                vehicleType,
                availableAtEnd,
                demandSignals,
                demandSignals,
                0,
                availableAtEnd < 3 && demandSignals > 10,
                DemandSlot.BalanceStatus.BALANCED);
    }

    private static final class FakeDemandMartReader implements DemandMartReader {
        private final DemandSnapshot snapshot;
        private int findLatestCalls;
        private int findByHourCalls;
        private Instant lastRequestedHour;

        private FakeDemandMartReader(DemandSnapshot snapshot) {
            this.snapshot = snapshot;
        }

        @Override
        public Optional<DemandSnapshot> findByHourStart(Instant hourStart) {
            findByHourCalls++;
            lastRequestedHour = hourStart;
            return Optional.ofNullable(snapshot);
        }

        @Override
        public Optional<DemandSnapshot> findLatest() {
            findLatestCalls++;
            return Optional.ofNullable(snapshot);
        }
    }

    private static final class FakeEmittedHotspotStore implements EmittedHotspotStore {
        private final Set<String> claimedKeys = new HashSet<>();
        private int claimCalls;

        @Override
        public boolean tryClaim(
                Instant hourStart,
                ZoneId zoneId,
                VehicleType vehicleType,
                RelocationStrategyType strategy,
                String correlationId) {
            claimCalls++;
            String key = hourStart + "|" + zoneId.value() + "|" + vehicleType.name() + "|" + strategy.name();
            return claimedKeys.add(key);
        }
    }

    private static final class RecordingEventPublisher implements HotspotEventPublisher {
        private final List<DemandHotspotEvent> publishedEvents = new ArrayList<>();

        @Override
        public void publish(DemandHotspotEvent event) {
            publishedEvents.add(event);
        }
    }
}
