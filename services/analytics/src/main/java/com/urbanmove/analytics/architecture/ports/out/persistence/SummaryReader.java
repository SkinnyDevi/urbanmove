package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.out.Lookup;

/** Puerto de salida para consultar la proyección consolidada `DM_SUMMARY`. */
public interface SummaryReader {

    Lookup<AnalyticsSummary> findSummary(PeriodType periodType, PeriodId period);
}
