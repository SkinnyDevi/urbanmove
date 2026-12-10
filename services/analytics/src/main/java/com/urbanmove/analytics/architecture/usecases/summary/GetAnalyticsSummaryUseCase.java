package com.urbanmove.analytics.architecture.usecases.summary;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.in.summary.GetAnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.out.Lookup;
import com.urbanmove.analytics.architecture.ports.out.persistence.SummaryReader;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: consultar el resumen consolidado de KPIs para el dashboard operativo. */
public final class GetAnalyticsSummaryUseCase implements GetAnalyticsSummary {

    private final SummaryReader summaryReader;
    private final Clock clock;

    public GetAnalyticsSummaryUseCase(SummaryReader summaryReader, Clock clock) {
        this.summaryReader = Objects.requireNonNull(summaryReader, "summaryReader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Query query) {
        if (query.caller() == null
                || (!query.caller().hasRole(Role.MAINTENANCE) && !query.caller().hasRole(Role.ADMIN))) {
            return new Result.Forbidden();
        }
        PeriodType periodType = query.periodType() != null ? query.periodType() : PeriodType.DAY;
        return switch (summaryReader.findSummary(periodType, query.period())) {
            case Lookup.Found<AnalyticsSummary>(AnalyticsSummary summary) -> new Result.Success(summary);
            case Lookup.NotFound<AnalyticsSummary> ignored -> {
                PeriodId fallbackPeriod = query.period() != null ? query.period() : PeriodId.ALL;
                yield new Result.Success(AnalyticsSummary.empty(periodType, fallbackPeriod, clock.instant()));
            }
        };
    }
}
