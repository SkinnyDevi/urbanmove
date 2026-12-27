package com.urbanmove.relocationengine.architecture.usecases.evaluation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;

import java.util.List;

/**
 * Strategy port for converting a {@code dm_demand} snapshot into relocation proposals (AGENTS.md §5.4).
 *
 * <p>New algorithms (such as a predictive model) can be plugged in without modifying the use case.
 */
public interface RelocationDecisionStrategy {

    /** Returns the contract identifier for this relocation strategy. */
    RelocationStrategyType strategyType();

    /** Evaluates the demand snapshot and returns generated proposals plus unserved hotspots. */
    DecisionOutcome evaluate(DemandSnapshot snapshot);

    /** Proposals produced alongside any deficit hotspots lacking an eligible surplus source zone. */
    record DecisionOutcome(List<RelocationProposal> proposals, List<DemandSlot> skippedWithoutSurplus) {

        public DecisionOutcome {
            proposals = proposals == null ? List.of() : List.copyOf(proposals);
            skippedWithoutSurplus = skippedWithoutSurplus == null ? List.of() : List.copyOf(skippedWithoutSurplus);
        }
    }
}
