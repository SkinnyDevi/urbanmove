package com.urbanmove.relocationengine.architecture.model.relocation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;

/** Outcome metrics produced by a single evaluation run of the relocation engine. */
public record EvaluationSummary(
        TimeSlot evaluatedWindow,
        RelocationStrategyType strategy,
        int slotsEvaluated,
        int hotspotsDetected,
        int proposalsPublished,
        int duplicatesSkipped,
        int skippedWithoutSurplus) {

    public EvaluationSummary {
        if (strategy == null)
            throw new IllegalArgumentException("strategy must not be null");
        if (slotsEvaluated < 0
                || hotspotsDetected < 0
                || proposalsPublished < 0
                || duplicatesSkipped < 0
                || skippedWithoutSurplus < 0)
            throw new IllegalArgumentException("evaluation summary counters must be >= 0");
    }

    /** Returns an empty summary when no demand snapshot is available for evaluation. */
    public static EvaluationSummary empty(RelocationStrategyType strategy) {
        return new EvaluationSummary(null, strategy, 0, 0, 0, 0, 0);
    }
}
