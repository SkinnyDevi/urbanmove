package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceView;
import com.urbanmove.analytics.architecture.ports.out.persistence.MaintenanceMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de MaintenanceMartReader para tests unitarios puros. */
public final class InMemoryMaintenanceMartReader implements MaintenanceMartReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private final Map<Key, List<MaintenanceMetrics>> store = new HashMap<>();
    private final Instant generatedAt;
    private int callCount;

    public InMemoryMaintenanceMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryMaintenanceMartReader addItem(PeriodType periodType, PeriodId period, MaintenanceMetrics item) {
        store.computeIfAbsent(new Key(periodType, period), ignored -> new ArrayList<>()).add(item);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public MaintenanceView findMaintenance(
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        List<MaintenanceMetrics> items = store.getOrDefault(new Key(periodType, targetPeriod), List.of()).stream()
                .filter(i -> zoneId == null || zoneId.equals(i.zoneId()))
                .filter(i -> vehicleType == null || vehicleType.equals(i.vehicleType()))
                .sorted(Comparator
                        .comparing((MaintenanceMetrics i) -> i.zoneId().value())
                        .thenComparing(i -> i.vehicleType().name()))
                .toList();
        return new MaintenanceView(periodType, targetPeriod, generatedAt, items);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(PeriodId.ALL);
    }
}
