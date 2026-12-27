package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.operations.OperationsView;
import com.urbanmove.analytics.architecture.ports.out.persistence.OperationsMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de OperationsMartReader para tests unitarios puros. */
public final class InMemoryOperationsMartReader implements OperationsMartReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private final Map<Key, List<OperationsMetrics>> store = new HashMap<>();
    private final Instant generatedAt;
    private int callCount;

    public InMemoryOperationsMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryOperationsMartReader addItem(PeriodType periodType, PeriodId period, OperationsMetrics item) {
        store.computeIfAbsent(new Key(periodType, period), ignored -> new ArrayList<>()).add(item);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public OperationsView findOperations(
            PeriodType periodType,
            PeriodId period,
            ZoneId sourceZoneId,
            ZoneId targetZoneId,
            VehicleType vehicleType,
            RelocationStrategy strategy) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        List<OperationsMetrics> items = store.getOrDefault(new Key(periodType, targetPeriod), List.of()).stream()
                .filter(i -> sourceZoneId == null || sourceZoneId.equals(i.sourceZoneId()))
                .filter(i -> targetZoneId == null || targetZoneId.equals(i.targetZoneId()))
                .filter(i -> vehicleType == null || vehicleType.equals(i.vehicleType()))
                .filter(i -> strategy == null || strategy.equals(i.strategy()))
                .sorted(Comparator
                        .comparing((OperationsMetrics i) -> i.sourceZoneId().value())
                        .thenComparing(i -> i.targetZoneId().value())
                        .thenComparing(i -> i.vehicleType().name())
                        .thenComparing(i -> i.strategy().name()))
                .toList();
        return new OperationsView(periodType, targetPeriod, generatedAt, items);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(PeriodId.ALL);
    }
}
