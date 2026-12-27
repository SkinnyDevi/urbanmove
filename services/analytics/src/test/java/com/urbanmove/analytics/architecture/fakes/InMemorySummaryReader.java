package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.out.Lookup;
import com.urbanmove.analytics.architecture.ports.out.persistence.SummaryReader;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/** Fake en memoria de SummaryReader para tests unitarios puros. */
public final class InMemorySummaryReader implements SummaryReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private final Map<Key, AnalyticsSummary> store = new HashMap<>();
    private int callCount;

    public InMemorySummaryReader save(AnalyticsSummary summary) {
        store.put(new Key(summary.periodType(), summary.period()), summary);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public Lookup<AnalyticsSummary> findSummary(PeriodType periodType, PeriodId period) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        if (targetPeriod == null) {
            return new Lookup.NotFound<>();
        }
        AnalyticsSummary found = store.get(new Key(periodType, targetPeriod));
        return found == null ? new Lookup.NotFound<>() : new Lookup.Found<>(found);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(null);
    }
}
