package com.urbanmove.relocationengine.architecture.usecases.evaluation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandThresholds;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Baseline heuristic relocation strategy matching deficit hotspots with surplus source zones.
 *
 * <p>Within a single evaluation run, each proposal decrements the chosen source zone's remaining
 * available pool so multiple hotspots do not over-allocate the same surplus zone.
 */
public final class ThresholdRuleRelocationStrategy implements RelocationDecisionStrategy {

    private static final Comparator<DemandSlot> DEFICIT_PRIORITY_COMPARATOR = Comparator
            .comparingInt(DemandSlot::demandSignals).reversed()
            .thenComparingInt(DemandSlot::availableAtEnd)
            .thenComparing(demandSlot -> demandSlot.zoneId().value());

    @Override
    public RelocationStrategyType strategyType() {
        return RelocationStrategyType.THRESHOLD_RULE;
    }

    @Override
    public DecisionOutcome evaluate(DemandSnapshot snapshot) {
        List<RelocationProposal> proposals = new ArrayList<>();
        List<DemandSlot> skippedWithoutSurplus = new ArrayList<>();
        DemandThresholds thresholds = snapshot.thresholds();

        for (VehicleType vehicleType : VehicleType.values())
            evaluateVehicleType(snapshot.slotsForVehicleType(vehicleType), thresholds, proposals, skippedWithoutSurplus);

        return new DecisionOutcome(proposals, skippedWithoutSurplus);
    }

    private void evaluateVehicleType(
            List<DemandSlot> vehicleSlots,
            DemandThresholds thresholds,
            List<RelocationProposal> proposals,
            List<DemandSlot> skippedWithoutSurplus) {
        if (vehicleSlots.isEmpty())
            return;

        Map<ZoneId, Integer> remainingAvailableByZone = buildRemainingPool(vehicleSlots);
        List<DemandSlot> deficitSlots = sortedDeficitSlots(vehicleSlots, thresholds);

        for (DemandSlot deficitSlot : deficitSlots) {
            Optional<DemandSlot> sourceCandidate = findBestSourceSlot(
                    deficitSlot,
                    vehicleSlots,
                    remainingAvailableByZone,
                    thresholds);

            if (sourceCandidate.isEmpty()) {
                skippedWithoutSurplus.add(deficitSlot);
                continue;
            }

            DemandSlot sourceSlot = sourceCandidate.get();
            int sourceRemaining = remainingAvailableByZone.get(sourceSlot.zoneId());
            int suggestedQuantity = computeSuggestedQuantity(deficitSlot, sourceRemaining, thresholds);
            remainingAvailableByZone.put(sourceSlot.zoneId(), sourceRemaining - suggestedQuantity);
            proposals.add(toProposal(deficitSlot, sourceSlot, suggestedQuantity));
        }
    }

    private static Map<ZoneId, Integer> buildRemainingPool(List<DemandSlot> vehicleSlots) {
        Map<ZoneId, Integer> remainingAvailableByZone = new HashMap<>();
        for (DemandSlot demandSlot : vehicleSlots)
            remainingAvailableByZone.put(demandSlot.zoneId(), demandSlot.availableAtEnd());
        return remainingAvailableByZone;
    }

    private static List<DemandSlot> sortedDeficitSlots(List<DemandSlot> vehicleSlots, DemandThresholds thresholds) {
        return vehicleSlots.stream()
                .filter(demandSlot -> demandSlot.isDeficitHotspot(thresholds))
                .sorted(DEFICIT_PRIORITY_COMPARATOR)
                .toList();
    }

    private static Optional<DemandSlot> findBestSourceSlot(
            DemandSlot deficitSlot,
            List<DemandSlot> vehicleSlots,
            Map<ZoneId, Integer> remainingAvailableByZone,
            DemandThresholds thresholds) {
        Comparator<DemandSlot> candidateComparator = (firstSlot, secondSlot) ->
                compareCandidates(firstSlot, secondSlot, remainingAvailableByZone);

        return vehicleSlots.stream()
                .filter(candidateSlot -> isEligibleSource(candidateSlot, deficitSlot, remainingAvailableByZone, thresholds))
                .min(candidateComparator);
    }

    private static boolean isEligibleSource(
            DemandSlot candidateSlot,
            DemandSlot deficitSlot,
            Map<ZoneId, Integer> remainingAvailableByZone,
            DemandThresholds thresholds) {
        if (candidateSlot.zoneId().equals(deficitSlot.zoneId()))
            return false;
        int remainingAvailable = remainingAvailableByZone.getOrDefault(candidateSlot.zoneId(), 0);
        return remainingAvailable >= thresholds.surplusMinAvailable();
    }

    private static int compareCandidates(
            DemandSlot firstSlot,
            DemandSlot secondSlot,
            Map<ZoneId, Integer> remainingAvailableByZone) {
        int firstRemaining = remainingAvailableByZone.get(firstSlot.zoneId());
        int secondRemaining = remainingAvailableByZone.get(secondSlot.zoneId());
        int firstNetSurplus = firstRemaining - firstSlot.demandSignals();
        int secondNetSurplus = secondRemaining - secondSlot.demandSignals();

        int surplusComparison = Integer.compare(secondNetSurplus, firstNetSurplus);
        if (surplusComparison != 0)
            return surplusComparison;

        int remainingComparison = Integer.compare(secondRemaining, firstRemaining);
        if (remainingComparison != 0)
            return remainingComparison;

        return firstSlot.zoneId().value().compareTo(secondSlot.zoneId().value());
    }

    private static int computeSuggestedQuantity(
            DemandSlot deficitSlot,
            int sourceRemaining,
            DemandThresholds thresholds) {
        int targetDeficit = Math.max(1, thresholds.targetAvailableVehicles() - deficitSlot.availableAtEnd());
        int transferableSurplus = sourceRemaining - thresholds.surplusReserve();
        return Math.max(1, Math.min(targetDeficit, transferableSurplus));
    }

    private static RelocationProposal toProposal(
            DemandSlot deficitSlot,
            DemandSlot sourceSlot,
            int suggestedQuantity) {
        return new RelocationProposal(
                deficitSlot.zoneId(),
                deficitSlot.vehicleType(),
                deficitSlot.timeSlot(),
                deficitSlot.availableAtEnd(),
                deficitSlot.demandSignals(),
                RelocationStrategyType.THRESHOLD_RULE,
                sourceSlot.zoneId(),
                suggestedQuantity);
    }
}
