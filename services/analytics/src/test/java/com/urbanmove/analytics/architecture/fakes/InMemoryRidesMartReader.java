package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.rides.RidesView;
import com.urbanmove.analytics.architecture.ports.out.persistence.RidesMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de RidesMartReader para tests unitarios puros. */
public final class InMemoryRidesMartReader implements RidesMartReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private final Map<Key, List<RideMetrics>> store = new HashMap<>();
    private final Instant generatedAt;
    private int callCount;

    public InMemoryRidesMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryRidesMartReader addItem(PeriodType periodType, PeriodId period, RideMetrics item) {
        store.computeIfAbsent(new Key(periodType, period), ignored -> new ArrayList<>()).add(item);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public RidesView findRides(
            PeriodType periodType,
            PeriodId period,
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            VehicleType vehicleType,
            TimeSlotLabel timeSlot) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        List<RideMetrics> items = store.getOrDefault(new Key(periodType, targetPeriod), List.of()).stream()
                .filter(i -> originZoneId == null || originZoneId.equals(i.originZoneId()))
                .filter(i -> destinationZoneId == null || destinationZoneId.equals(i.destinationZoneId()))
                .filter(i -> vehicleType == null || vehicleType.equals(i.vehicleType()))
                .filter(i -> timeSlot == null || timeSlot.equals(i.timeSlotLabel()))
                .sorted(Comparator
                        .comparing((RideMetrics i) -> i.originZoneId().value())
                        .thenComparing(i -> i.destinationZoneId().value())
                        .thenComparing(i -> i.timeSlotLabel().value())
                        .thenComparing(i -> i.vehicleType().name()))
                .toList();
        return new RidesView(periodType, targetPeriod, generatedAt, items);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(PeriodId.ALL);
    }
}
