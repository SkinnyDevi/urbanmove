package com.urbanmove.relocationengine.architecture.model;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandThresholds;
import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.model.relocation.EvaluationSummary;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for common value objects, demand model, and relocation domain records. */
final class CommonValueObjectsTest {

    private static final Instant HOUR_START = Instant.parse("2026-11-16T07:00:00.000Z");
    private static final TimeSlot WINDOW = TimeSlot.hourlyWindow(HOUR_START);

    @Test
    void zoneIdValidatesSlugPatternInParseAndConstructor() {
        assertEquals("tafira", ((ParseResult.Valid<ZoneId>) ZoneId.parse("tafira")).value().value());
        assertEquals("las-canteras", new ZoneId("las-canteras").value());
        assertEquals("zone-centro", new ZoneId("zone-centro").value());

        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("Zone_Centro"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("UPPER"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(""));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(null));
        assertThrows(IllegalArgumentException.class, () -> new ZoneId("bad_zone"));
    }

    @Test
    void vehicleTypeAndStrategyParseCaseInsensitively() {
        assertEquals(VehicleType.BIKE, ((ParseResult.Valid<VehicleType>) VehicleType.parse(" bike ")).value());
        assertEquals(VehicleType.SCOOTER, ((ParseResult.Valid<VehicleType>) VehicleType.parse("SCOOTER")).value());
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse(" "));
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, VehicleType.parse("CAR"));

        assertEquals(
                RelocationStrategyType.THRESHOLD_RULE,
                ((ParseResult.Valid<RelocationStrategyType>) RelocationStrategyType.parse(" threshold_rule ")).value());
        assertEquals(
                RelocationStrategyType.PREDICTIVE_MODEL,
                ((ParseResult.Valid<RelocationStrategyType>) RelocationStrategyType.parse("PREDICTIVE_MODEL")).value());
        assertInstanceOf(ParseResult.Invalid.class, RelocationStrategyType.parse(""));
        assertInstanceOf(ParseResult.Invalid.class, RelocationStrategyType.parse(null));
        assertInstanceOf(ParseResult.Invalid.class, RelocationStrategyType.parse("RANDOM"));
    }

    @Test
    void timeSlotEnforcesStrictOrderingAndHourlyFactory() {
        assertEquals(Instant.parse("2026-11-16T08:00:00.000Z"), WINDOW.end());
        assertThrows(IllegalArgumentException.class, () -> TimeSlot.hourlyWindow(null));
        assertThrows(IllegalArgumentException.class, () -> new TimeSlot(null, WINDOW.end()));
        assertThrows(IllegalArgumentException.class, () -> new TimeSlot(HOUR_START, null));
        assertThrows(IllegalArgumentException.class, () -> new TimeSlot(HOUR_START, HOUR_START));
        assertThrows(IllegalArgumentException.class, () -> new TimeSlot(WINDOW.end(), HOUR_START));
    }

    @Test
    void demandThresholdsExposeDefaultsAndEnforceBounds() {
        DemandThresholds defaults = DemandThresholds.DEFAULT;
        assertEquals(3, defaults.hotspotMaxAvailable());
        assertEquals(10, defaults.hotspotMinSignals());
        assertEquals(6, defaults.surplusMinAvailable());
        assertEquals(7, defaults.targetAvailableVehicles());
        assertEquals(3, defaults.surplusReserve());

        DemandThresholds customized = defaults.withTargetAndReserve(10, 4);
        assertEquals(10, customized.targetAvailableVehicles());
        assertEquals(4, customized.surplusReserve());
        assertEquals(defaults.surplusMinAvailable(), customized.surplusMinAvailable());

        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(0, 10, 6, 7, 3));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, -1, 6, 7, 3));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, 10, 0, 7, 0));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, 10, 6, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, 10, 6, 7, -1));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, 10, 6, 7, 6));
        assertThrows(IllegalArgumentException.class, () -> new DemandThresholds(3, 10, 6, 7, 7));
    }

    @Test
    void demandSlotEvaluatesHotspotBoundariesNetSurplusAndRejectsNegativeCounts() {
        DemandSlot hotspotSlot = slot("tafira", VehicleType.SCOOTER, 2, 11);
        assertTrue(hotspotSlot.isDeficitHotspot(DemandThresholds.DEFAULT));
        assertEquals(-9, hotspotSlot.netSurplus());

        assertFalse(slot("tafira", VehicleType.SCOOTER, 3, 11).isDeficitHotspot(DemandThresholds.DEFAULT));
        assertFalse(slot("tafira", VehicleType.SCOOTER, 2, 10).isDeficitHotspot(DemandThresholds.DEFAULT));
        assertEquals(8, slot("las-canteras", VehicleType.SCOOTER, 10, 2).netSurplus());

        assertThrows(IllegalArgumentException.class, () -> new DemandSlot(
                WINDOW, new ZoneId("tafira"), VehicleType.SCOOTER, -1, 0, 0, 0, false, DemandSlot.BalanceStatus.BALANCED));
        assertThrows(IllegalArgumentException.class, () -> new DemandSlot(
                WINDOW, new ZoneId("tafira"), VehicleType.SCOOTER, 0, -1, 0, 0, false, DemandSlot.BalanceStatus.BALANCED));
    }

    @Test
    void demandSnapshotFiltersByVehicleTypeAndDefensivelyCopies() {
        DemandSlot scooterSlot = slot("tafira", VehicleType.SCOOTER, 2, 14);
        DemandSlot bikeSlot = slot("las-canteras", VehicleType.BIKE, 9, 1);
        List<DemandSlot> mutableSlots = new ArrayList<>(List.of(scooterSlot, bikeSlot));

        DemandSnapshot snapshot = new DemandSnapshot(WINDOW, DemandThresholds.DEFAULT, mutableSlots, HOUR_START);
        mutableSlots.clear();

        assertFalse(snapshot.isEmpty());
        assertEquals(2, snapshot.slots().size());
        assertEquals(List.of(scooterSlot), snapshot.slotsForVehicleType(VehicleType.SCOOTER));
        assertEquals(List.of(bikeSlot), snapshot.slotsForVehicleType(VehicleType.BIKE));
        assertTrue(new DemandSnapshot(WINDOW, DemandThresholds.DEFAULT, null, HOUR_START).isEmpty());
    }

    @Test
    void relocationProposalAndEventValidateInvariantsAndEnvelopeDefaults() {
        ZoneId targetZone = new ZoneId("tafira");
        ZoneId sourceZone = new ZoneId("las-canteras");
        RelocationProposal proposal = new RelocationProposal(
                targetZone,
                VehicleType.SCOOTER,
                WINDOW,
                2,
                14,
                RelocationStrategyType.THRESHOLD_RULE,
                sourceZone,
                5);

        assertThrows(IllegalArgumentException.class, () -> new RelocationProposal(
                targetZone, VehicleType.SCOOTER, WINDOW, 2, 14, RelocationStrategyType.THRESHOLD_RULE, targetZone, 5));
        assertThrows(IllegalArgumentException.class, () -> new RelocationProposal(
                targetZone, VehicleType.SCOOTER, WINDOW, 2, 14, RelocationStrategyType.THRESHOLD_RULE, sourceZone, 0));

        DemandHotspotEvent event = DemandHotspotEvent.fromProposal("evt-1", WINDOW.end(), "corr-1", proposal);
        assertEquals("urbanmove.relocation-engine", event.source());
        assertEquals("DemandHotspotDetected", event.eventType());
        assertEquals("1.0.0", event.schemaVersion());
        assertEquals("corr-1", event.correlationId());
        assertEquals(proposal, event.proposal());

        assertThrows(IllegalArgumentException.class, () -> DemandHotspotEvent.fromProposal(" ", WINDOW.end(), "corr-1", proposal));
        assertThrows(IllegalArgumentException.class, () -> DemandHotspotEvent.fromProposal("evt-1", WINDOW.end(), "", proposal));
    }

    @Test
    void evaluationSummaryCreatesEmptyAndRejectsNegativeCounters() {
        EvaluationSummary emptySummary = EvaluationSummary.empty(RelocationStrategyType.THRESHOLD_RULE);
        assertNull(emptySummary.evaluatedWindow());
        assertEquals(RelocationStrategyType.THRESHOLD_RULE, emptySummary.strategy());
        assertEquals(0, emptySummary.slotsEvaluated());
        assertEquals(0, emptySummary.hotspotsDetected());
        assertEquals(0, emptySummary.proposalsPublished());
        assertEquals(0, emptySummary.duplicatesSkipped());
        assertEquals(0, emptySummary.skippedWithoutSurplus());

        assertThrows(IllegalArgumentException.class, () -> new EvaluationSummary(
                WINDOW, RelocationStrategyType.THRESHOLD_RULE, -1, 0, 0, 0, 0));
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
}
