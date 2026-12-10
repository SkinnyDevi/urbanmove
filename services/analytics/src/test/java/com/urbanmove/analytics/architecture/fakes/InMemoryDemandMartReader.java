package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.demand.DemandThresholds;
import com.urbanmove.analytics.architecture.model.demand.DemandView;
import com.urbanmove.analytics.architecture.ports.out.persistence.DemandMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de DemandMartReader para tests unitarios puros. */
public final class InMemoryDemandMartReader implements DemandMartReader {

    private final Map<DemandGrain, List<DemandSlot>> slotsByGrain = new EnumMap<>(DemandGrain.class);
    private final Instant generatedAt;
    private int callCount;

    public InMemoryDemandMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryDemandMartReader addSlot(DemandGrain grain, DemandSlot slot) {
        slotsByGrain.computeIfAbsent(grain, ignored -> new ArrayList<>()).add(slot);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public DemandView findDemand(
            DemandGrain grain,
            ZoneId zoneId,
            VehicleType vehicleType,
            InstantRange range,
            boolean onlyHotspots) {
        callCount++;
        List<DemandSlot> source = slotsByGrain.getOrDefault(grain, List.of());
        List<DemandSlot> filtered = source.stream()
                .filter(s -> zoneId == null || zoneId.equals(s.zoneId()))
                .filter(s -> vehicleType == null || vehicleType.equals(s.vehicleType()))
                .filter(s -> !onlyHotspots || s.hotspot())
                .filter(s -> withinRange(s.timeSlot().start(), range))
                .sorted(Comparator
                        .comparing((DemandSlot s) -> s.timeSlot().start())
                        .thenComparing(s -> s.zoneId().value())
                        .thenComparing(s -> s.vehicleType() == null ? "" : s.vehicleType().name()))
                .toList();
        return new DemandView(grain, generatedAt, DemandThresholds.DEFAULT, filtered);
    }

    private static boolean withinRange(Instant instant, InstantRange range) {
        if (range == null) {
            return true;
        }
        if (range.start() != null && instant.isBefore(range.start())) {
            return false;
        }
        return range.end() == null || !instant.isAfter(range.end());
    }
}
