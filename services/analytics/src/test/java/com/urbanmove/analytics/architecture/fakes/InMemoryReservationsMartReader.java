package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationsView;
import com.urbanmove.analytics.architecture.ports.out.persistence.ReservationsMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de ReservationsMartReader para tests unitarios puros. */
public final class InMemoryReservationsMartReader implements ReservationsMartReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private final Map<Key, List<ReservationMetrics>> store = new HashMap<>();
    private final Instant generatedAt;
    private int callCount;

    public InMemoryReservationsMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryReservationsMartReader addItem(PeriodType periodType, PeriodId period, ReservationMetrics item) {
        store.computeIfAbsent(new Key(periodType, period), ignored -> new ArrayList<>()).add(item);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public ReservationsView findReservations(
            PeriodType periodType,
            PeriodId period,
            ZoneId zoneId,
            VehicleType vehicleType) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        List<ReservationMetrics> items = store.getOrDefault(new Key(periodType, targetPeriod), List.of()).stream()
                .filter(i -> zoneId == null || zoneId.equals(i.zoneId()))
                .filter(i -> vehicleType == null || vehicleType.equals(i.vehicleType()))
                .sorted(Comparator
                        .comparing((ReservationMetrics i) -> i.zoneId().value())
                        .thenComparing(i -> i.vehicleType().name()))
                .toList();
        return new ReservationsView(periodType, targetPeriod, generatedAt, items);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(PeriodId.ALL);
    }
}
