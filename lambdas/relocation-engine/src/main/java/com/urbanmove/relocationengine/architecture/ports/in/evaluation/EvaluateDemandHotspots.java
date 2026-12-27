package com.urbanmove.relocationengine.architecture.ports.in.evaluation;

import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.relocation.EvaluationSummary;

import java.time.Instant;
import java.util.List;

/** Inbound port for evaluating {@code dm_demand} hotspots and publishing relocation proposals. */
public interface EvaluateDemandHotspots {

    /** Executes one demand hotspot evaluation pass and returns its summary metrics. */
    Result execute(Command command);

    /** Invocation parameters for a scheduled or manual demand evaluation run. */
    record Command(Instant requestedHourStart, boolean forceRepublish, String correlationId) {

        public Command {
            if (correlationId == null || correlationId.isBlank())
                throw new IllegalArgumentException("correlationId must not be blank");
        }
    }

    /** Wrapper around the metrics and skipped deficit slots produced by an evaluation run. */
    record Result(EvaluationSummary summary, List<DemandSlot> skippedWithoutSurplus) {

        public Result {
            if (summary == null)
                throw new IllegalArgumentException("summary must not be null");
            skippedWithoutSurplus = skippedWithoutSurplus == null ? List.of() : List.copyOf(skippedWithoutSurplus);
        }
    }
}
