package com.urbanmove.analytics.architecture.ports.in.summary;

import com.urbanmove.analytics.architecture.model.access.Caller;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;

/** Puerto de entrada: consultar el resumen consolidado de KPIs de los 7 Data Marts. */
public interface GetAnalyticsSummary {

    Result execute(Query query);

    record Query(Caller caller, PeriodType periodType, PeriodId period) {
    }

    sealed interface Result permits Result.Success, Result.Forbidden {

        record Success(AnalyticsSummary summary) implements Result {
        }

        record Forbidden() implements Result {
        }
    }
}
