package com.urbanmove.relocationengine.architecture.usecases.evaluation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandThresholds;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for {@link ThresholdRuleRelocationStrategy} covering matching, ranking, and pool depletion. */
final class ThresholdRuleRelocationStrategyTest {

    private static final Instant HOUR_START = Instant.parse("2026-11-16T07:00:00.000Z");
    private static final TimeSlot WINDOW = TimeSlot.hourlyWindow(HOUR_START);

    private final ThresholdRuleRelocationStrategy strategy = new ThresholdRuleRelocationStrategy();

    @Test
    void matchesBaselineHotspotFromAsyncApiExample() {
        DemandSnapshot snapshot = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("tafira", VehicleType.SCOOTER, 2, 14),
                slot("las-canteras", VehicleType.SCOOTER, 10, 2));

        RelocationDecisionStrategy.DecisionOutcome outcome = strategy.evaluate(snapshot);

        assertEquals(RelocationStrategyType.THRESHOLD_RULE, strategy.strategyType());
        assertEquals(1, outcome.proposals().size());
        assertTrue(outcome.skippedWithoutSurplus().isEmpty());

        RelocationProposal proposal = outcome.proposals().getFirst();
        assertEquals(new ZoneId("tafira"), proposal.targetZoneId());
        assertEquals(VehicleType.SCOOTER, proposal.vehicleType());
        assertEquals(WINDOW, proposal.timeSlot());
        assertEquals(2, proposal.availableVehicles());
        assertEquals(14, proposal.demandSignals());
        assertEquals(RelocationStrategyType.THRESHOLD_RULE, proposal.strategy());
        assertEquals(new ZoneId("las-canteras"), proposal.suggestedSourceZoneId());
        assertEquals(5, proposal.suggestedQuantity());
    }

    @Test
    void ranksCandidatesByNetSurplusThenAvailableThenZoneIdAscending() {
        DemandSnapshot netSurplusWins = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("hotspot", VehicleType.SCOOTER, 1, 15),
                slot("busy-source", VehicleType.SCOOTER, 12, 10),
                slot("calm-source", VehicleType.SCOOTER, 9, 1));
        assertEquals(
                new ZoneId("calm-source"),
                strategy.evaluate(netSurplusWins).proposals().getFirst().suggestedSourceZoneId());

        DemandSnapshot availableWinsOnNetSurplusTie = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("hotspot", VehicleType.SCOOTER, 1, 15),
                slot("smaller-source", VehicleType.SCOOTER, 8, 2),
                slot("larger-source", VehicleType.SCOOTER, 10, 4));
        assertEquals(
                new ZoneId("larger-source"),
                strategy.evaluate(availableWinsOnNetSurplusTie).proposals().getFirst().suggestedSourceZoneId());

        DemandSnapshot zoneIdWinsOnFullTie = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("hotspot", VehicleType.SCOOTER, 1, 15),
                slot("beta", VehicleType.SCOOTER, 9, 2),
                slot("alpha", VehicleType.SCOOTER, 9, 2));
        assertEquals(
                new ZoneId("alpha"),
                strategy.evaluate(zoneIdWinsOnFullTie).proposals().getFirst().suggestedSourceZoneId());
    }

    @Test
    void depletesSurplusPoolWithinRunAndSkipsWhenSourceDropsBelowMinimum() {
        DemandSnapshot exhaustedAfterFirst = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("high-demand", VehicleType.SCOOTER, 2, 20),
                slot("lower-demand", VehicleType.SCOOTER, 2, 12),
                slot("single-source", VehicleType.SCOOTER, 10, 1));

        RelocationDecisionStrategy.DecisionOutcome exhaustedOutcome = strategy.evaluate(exhaustedAfterFirst);
        assertEquals(1, exhaustedOutcome.proposals().size());
        assertEquals(new ZoneId("high-demand"), exhaustedOutcome.proposals().getFirst().targetZoneId());
        assertEquals(5, exhaustedOutcome.proposals().getFirst().suggestedQuantity());
        assertEquals(1, exhaustedOutcome.skippedWithoutSurplus().size());
        assertEquals(new ZoneId("lower-demand"), exhaustedOutcome.skippedWithoutSurplus().getFirst().zoneId());

        DemandSnapshot reusedWhileAboveMinimum = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("high-demand", VehicleType.SCOOTER, 2, 20),
                slot("lower-demand", VehicleType.SCOOTER, 2, 12),
                slot("large-source", VehicleType.SCOOTER, 14, 1));

        RelocationDecisionStrategy.DecisionOutcome reusedOutcome = strategy.evaluate(reusedWhileAboveMinimum);
        assertEquals(2, reusedOutcome.proposals().size());
        assertTrue(reusedOutcome.skippedWithoutSurplus().isEmpty());
        assertEquals(5, reusedOutcome.proposals().get(0).suggestedQuantity());
        assertEquals(5, reusedOutcome.proposals().get(1).suggestedQuantity());
    }

    @Test
    void recordsHotspotAsSkippedWhenNoEligibleSurplusZoneExists() {
        DemandSlot unservedHotspot = slot("tafira", VehicleType.SCOOTER, 1, 16);
        DemandSnapshot snapshot = snapshotWith(
                DemandThresholds.DEFAULT,
                unservedHotspot,
                slot("centro", VehicleType.SCOOTER, 5, 1));

        RelocationDecisionStrategy.DecisionOutcome outcome = strategy.evaluate(snapshot);
        assertTrue(outcome.proposals().isEmpty());
        assertEquals(List.of(unservedHotspot), outcome.skippedWithoutSurplus());
    }

    @Test
    void respectsConfiguredTargetAvailableVehiclesAndSurplusReserve() {
        DemandThresholds customThresholds = DemandThresholds.DEFAULT.withTargetAndReserve(10, 4);
        DemandSnapshot snapshot = snapshotWith(
                customThresholds,
                slot("tafira", VehicleType.SCOOTER, 1, 15),
                slot("las-canteras", VehicleType.SCOOTER, 8, 1));

        RelocationDecisionStrategy.DecisionOutcome outcome = strategy.evaluate(snapshot);
        assertEquals(1, outcome.proposals().size());
        assertEquals(4, outcome.proposals().getFirst().suggestedQuantity());
    }

    @Test
    void isolatesVehicleTypesWhenMatchingSurplusZones() {
        DemandSlot scooterHotspot = slot("tafira", VehicleType.SCOOTER, 1, 15);
        DemandSnapshot snapshot = snapshotWith(
                DemandThresholds.DEFAULT,
                scooterHotspot,
                slot("las-canteras", VehicleType.BIKE, 12, 1));

        RelocationDecisionStrategy.DecisionOutcome outcome = strategy.evaluate(snapshot);
        assertTrue(outcome.proposals().isEmpty());
        assertEquals(List.of(scooterHotspot), outcome.skippedWithoutSurplus());
    }

    @Test
    void ignoresNonHotspotSlots() {
        DemandSnapshot snapshot = snapshotWith(
                DemandThresholds.DEFAULT,
                slot("enough-available", VehicleType.SCOOTER, 3, 25),
                slot("low-demand", VehicleType.SCOOTER, 0, 10),
                slot("surplus", VehicleType.SCOOTER, 12, 1));

        RelocationDecisionStrategy.DecisionOutcome outcome = strategy.evaluate(snapshot);
        assertTrue(outcome.proposals().isEmpty());
        assertTrue(outcome.skippedWithoutSurplus().isEmpty());
    }

    private static DemandSnapshot snapshotWith(DemandThresholds thresholds, DemandSlot... slots) {
        return new DemandSnapshot(WINDOW, thresholds, List.of(slots), WINDOW.end());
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
