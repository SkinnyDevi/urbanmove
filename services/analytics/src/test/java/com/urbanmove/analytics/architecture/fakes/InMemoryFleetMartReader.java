package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;
import com.urbanmove.analytics.architecture.ports.out.persistence.FleetMartReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Fake en memoria de FleetMartReader para tests unitarios puros. */
public final class InMemoryFleetMartReader implements FleetMartReader {

    private final List<FleetStateBreakdown> items = new ArrayList<>();
    private final Instant snapshotAt;
    private final Instant generatedAt;
    private int callCount;

    public InMemoryFleetMartReader(Instant snapshotAt, Instant generatedAt) {
        this.snapshotAt = snapshotAt;
        this.generatedAt = generatedAt;
    }

    public InMemoryFleetMartReader addItem(FleetStateBreakdown item) {
        items.add(item);
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public FleetView findFleet(ZoneId zoneId, VehicleType vehicleType) {
        callCount++;
        List<FleetStateBreakdown> filtered = items.stream()
                .filter(b -> zoneId == null || zoneId.value().equals(b.zoneRef().asNullableValue()))
                .filter(b -> vehicleType == null || vehicleType.equals(b.vehicleType()))
                .sorted(Comparator
                        .comparing((FleetStateBreakdown b) -> b.zoneRef().isPresent()
                                ? b.zoneRef().asNullableValue()
                                : "")
                        .thenComparing(b -> b.vehicleType().name()))
                .toList();
        return new FleetView(snapshotAt, generatedAt, filtered);
    }
}
