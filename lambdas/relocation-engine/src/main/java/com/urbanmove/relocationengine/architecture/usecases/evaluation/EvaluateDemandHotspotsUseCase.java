package com.urbanmove.relocationengine.architecture.usecases.evaluation;

import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSnapshot;
import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.model.relocation.EvaluationSummary;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;
import com.urbanmove.relocationengine.architecture.ports.in.evaluation.EvaluateDemandHotspots;
import com.urbanmove.relocationengine.architecture.ports.out.demand.DemandMartReader;
import com.urbanmove.relocationengine.architecture.ports.out.events.HotspotEventPublisher;
import com.urbanmove.relocationengine.architecture.ports.out.idempotency.EmittedHotspotStore;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Orchestrates loading a {@code dm_demand} window, executing the configured relocation strategy,
 * claiming idempotency rights, and publishing {@code DemandHotspotDetected} events.
 */
public final class EvaluateDemandHotspotsUseCase implements EvaluateDemandHotspots {

    private final DemandMartReader demandMartReader;
    private final RelocationDecisionStrategy decisionStrategy;
    private final EmittedHotspotStore emittedHotspotStore;
    private final HotspotEventPublisher hotspotEventPublisher;
    private final Clock clock;
    private final Supplier<String> eventIdGenerator;

    public EvaluateDemandHotspotsUseCase(
            DemandMartReader demandMartReader,
            RelocationDecisionStrategy decisionStrategy,
            EmittedHotspotStore emittedHotspotStore,
            HotspotEventPublisher hotspotEventPublisher,
            Clock clock,
            Supplier<String> eventIdGenerator) {
        this.demandMartReader = Objects.requireNonNull(demandMartReader, "demandMartReader");
        this.decisionStrategy = Objects.requireNonNull(decisionStrategy, "decisionStrategy");
        this.emittedHotspotStore = Objects.requireNonNull(emittedHotspotStore, "emittedHotspotStore");
        this.hotspotEventPublisher = Objects.requireNonNull(hotspotEventPublisher, "hotspotEventPublisher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
    }

    @Override
    public Result execute(Command command) {
        RelocationStrategyType strategyType = decisionStrategy.strategyType();
        Optional<DemandSnapshot> snapshotOption = resolveSnapshot(command);
        if (snapshotOption.isEmpty())
            return new Result(EvaluationSummary.empty(strategyType), List.of());

        DemandSnapshot snapshot = snapshotOption.get();
        if (snapshot.isEmpty())
            return new Result(new EvaluationSummary(snapshot.window(), strategyType, 0, 0, 0, 0, 0), List.of());

        RelocationDecisionStrategy.DecisionOutcome outcome = decisionStrategy.evaluate(snapshot);
        PublishCounts publishCounts = publishProposals(outcome.proposals(), command);
        int skippedCount = outcome.skippedWithoutSurplus().size();
        int hotspotsDetected = outcome.proposals().size() + skippedCount;

        EvaluationSummary summary = new EvaluationSummary(
                snapshot.window(),
                strategyType,
                snapshot.slots().size(),
                hotspotsDetected,
                publishCounts.proposalsPublished(),
                publishCounts.duplicatesSkipped(),
                skippedCount);
        return new Result(summary, outcome.skippedWithoutSurplus());
    }

    private Optional<DemandSnapshot> resolveSnapshot(Command command) {
        if (command.requestedHourStart() != null)
            return demandMartReader.findByHourStart(command.requestedHourStart());
        return demandMartReader.findLatest();
    }

    private PublishCounts publishProposals(List<RelocationProposal> proposals, Command command) {
        int proposalsPublished = 0;
        int duplicatesSkipped = 0;

        for (RelocationProposal proposal : proposals) {
            if (!shouldPublish(proposal, command)) {
                duplicatesSkipped++;
                continue;
            }
            publishProposal(proposal, command.correlationId());
            proposalsPublished++;
        }

        return new PublishCounts(proposalsPublished, duplicatesSkipped);
    }

    private boolean shouldPublish(RelocationProposal proposal, Command command) {
        if (command.forceRepublish())
            return true;
        return emittedHotspotStore.tryClaim(
                proposal.timeSlot().start(),
                proposal.targetZoneId(),
                proposal.vehicleType(),
                proposal.strategy(),
                command.correlationId());
    }

    private void publishProposal(RelocationProposal proposal, String correlationId) {
        DemandHotspotEvent event = DemandHotspotEvent.fromProposal(
                eventIdGenerator.get(),
                clock.instant(),
                correlationId,
                proposal);
        hotspotEventPublisher.publish(event);
    }

    private record PublishCounts(int proposalsPublished, int duplicatesSkipped) {
    }
}
