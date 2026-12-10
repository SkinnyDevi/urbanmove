package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import java.util.Objects;

import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;

/** Caso de uso principal de construcción y materialización de los 7 Data Marts. */
public final class BuildDataMartsUseCase implements BuildDataMarts {

    private final TrustedEventSource trustedEventSource;
    private final CuratedMartWriter curatedMartWriter;
    private final AnalyticsMartStore analyticsMartStore;
    private final BuilderStateStore builderStateStore;
    private final ProcessedEventStore processedEventStore;

    public BuildDataMartsUseCase(
            TrustedEventSource trustedEventSource,
            CuratedMartWriter curatedMartWriter,
            AnalyticsMartStore analyticsMartStore,
            BuilderStateStore builderStateStore,
            ProcessedEventStore processedEventStore) {
        this.trustedEventSource = Objects.requireNonNull(trustedEventSource, "trustedEventSource");
        this.curatedMartWriter = Objects.requireNonNull(curatedMartWriter, "curatedMartWriter");
        this.analyticsMartStore = Objects.requireNonNull(analyticsMartStore, "analyticsMartStore");
        this.builderStateStore = Objects.requireNonNull(builderStateStore, "builderStateStore");
        this.processedEventStore = Objects.requireNonNull(processedEventStore, "processedEventStore");
    }

    @Override
    public Result execute(Command command) {
        // Scaffold inicial de Fase 1 - 2.1; la lógica completa se implementa en 2.2 y 2.3.
        return switch (command) {
            case Command.IncrementalFromKeys ignored -> new Result(0, 0, 0, 0);
            case Command.RebuildFromPrefix ignored -> new Result(0, 0, 0, 0);
        };
    }
}
