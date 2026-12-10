package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Caso de uso principal de construcción y materialización de los 7 Data Marts. */
public final class BuildDataMartsUseCase implements BuildDataMarts {

    private final TrustedEventSource trustedEventSource;
    private final CuratedMartWriter curatedMartWriter;
    private final AnalyticsMartStore analyticsMartStore;
    private final BuilderStateStore builderStateStore;
    private final ProcessedEventStore processedEventStore;
    private final Clock clock;

    public BuildDataMartsUseCase(
            TrustedEventSource trustedEventSource,
            CuratedMartWriter curatedMartWriter,
            AnalyticsMartStore analyticsMartStore,
            BuilderStateStore builderStateStore,
            ProcessedEventStore processedEventStore) {
        this(
                trustedEventSource,
                curatedMartWriter,
                analyticsMartStore,
                builderStateStore,
                processedEventStore,
                Clock.systemUTC());
    }

    public BuildDataMartsUseCase(
            TrustedEventSource trustedEventSource,
            CuratedMartWriter curatedMartWriter,
            AnalyticsMartStore analyticsMartStore,
            BuilderStateStore builderStateStore,
            ProcessedEventStore processedEventStore,
            Clock clock) {
        this.trustedEventSource = Objects.requireNonNull(trustedEventSource, "trustedEventSource");
        this.curatedMartWriter = Objects.requireNonNull(curatedMartWriter, "curatedMartWriter");
        this.analyticsMartStore = Objects.requireNonNull(analyticsMartStore, "analyticsMartStore");
        this.builderStateStore = Objects.requireNonNull(builderStateStore, "builderStateStore");
        this.processedEventStore = Objects.requireNonNull(processedEventStore, "processedEventStore");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        return switch (command) {
            case Command.IncrementalFromKeys incremental -> executeIncremental(incremental);
            case Command.RebuildFromPrefix rebuild -> executeRebuild(rebuild);
        };
    }

    private Result executeIncremental(Command.IncrementalFromKeys command) {
        List<TrustedEvent> loaded = trustedEventSource.readByKeys(command.objectKeys());
        List<TrustedEvent> sorted = EventOrdering.sort(loaded);

        Set<String> seenInBatch = new HashSet<>();
        List<TrustedEvent> uniqueEvents = new ArrayList<>();
        int duplicatesIgnored = 0;
        Instant processedAt = clock.instant();

        for (TrustedEvent event : sorted) {
            if (!seenInBatch.add(event.eventId())) {
                duplicatesIgnored++;
                continue;
            }
            if (!processedEventStore.markIfNew(event.eventId(), event.correlationId(), processedAt)) {
                duplicatesIgnored++;
                continue;
            }
            uniqueEvents.add(event);
        }

        // La materialización en los 7 Data Marts (Fase 1 - 2.3) consumirá uniqueEvents.
        return new Result(loaded.size(), uniqueEvents.size(), duplicatesIgnored, 0);
    }

    private Result executeRebuild(Command.RebuildFromPrefix command) {
        List<TrustedEvent> loaded = trustedEventSource.readByPrefix(command.prefix());
        List<TrustedEvent> sorted = EventOrdering.sort(loaded);

        Set<String> seenInBatch = new HashSet<>();
        List<TrustedEvent> uniqueEvents = new ArrayList<>();
        int duplicatesIgnored = 0;

        for (TrustedEvent event : sorted) {
            if (!seenInBatch.add(event.eventId())) {
                duplicatesIgnored++;
                continue;
            }
            uniqueEvents.add(event);
        }

        // La materialización completa de los 7 Data Marts se añadirá en Fase 1 - 2.3.
        return new Result(loaded.size(), uniqueEvents.size(), duplicatesIgnored, 0);
    }
}
