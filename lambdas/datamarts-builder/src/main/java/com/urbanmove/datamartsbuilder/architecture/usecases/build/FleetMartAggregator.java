package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart.FleetStateBreakdown;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Construye dm_fleet a partir de la instantánea actual de VehicleTracker
 * (incluye soporte ADR-004 y ADR-006).
 */
final class FleetMartAggregator {

	private record FleetKey(ZoneRef zoneRef, VehicleType vehicleType) implements Comparable<FleetKey> {
		@Override
		public int compareTo(FleetKey other) {
			String left = zoneRef.isPresent() ? zoneRef.asNullableValue() : "";
			String right = other.zoneRef.isPresent() ? other.zoneRef.asNullableValue() : "";
			int cmp = left.compareTo(right);
			return cmp != 0 ? cmp : vehicleType.name().compareTo(other.vehicleType.name());
		}
	}

	private static final class Counters {
		int available;
		int reserved;
		int inUse;
		int lowBattery;
		int withdrawn;
		int retired;
	}

	FleetMart aggregate(Map<VehicleId, VehicleTracker> fleet, Instant snapshotAt, Instant generatedAt) {
		Map<FleetKey, Counters> grouped = new TreeMap<>();
		for (VehicleTracker tracker : fleet.values()) {
			FleetKey key = new FleetKey(tracker.lastKnownZone(), tracker.vehicleType());
			Counters counters = grouped.computeIfAbsent(key, ignored -> new Counters());
			switch (tracker.state()) {
				case AVAILABLE -> counters.available++;
				case RESERVED -> counters.reserved++;
				case IN_USE -> counters.inUse++;
				case LOW_BATTERY -> counters.lowBattery++;
				case WITHDRAWN, CHARGING, REPAIRING, READY_FOR_SERVICE -> counters.withdrawn++;
				case RETIRED -> counters.retired++;
			}
		}

		List<FleetStateBreakdown> items = new ArrayList<>(grouped.size());
		for (Map.Entry<FleetKey, Counters> entry : grouped.entrySet()) {
			FleetKey key = entry.getKey();
			Counters counters = entry.getValue();
			int total = counters.available + counters.reserved + counters.inUse
					+ counters.lowBattery + counters.withdrawn + counters.retired;
			int activeFleet = total - counters.retired;
			items.add(new FleetStateBreakdown(
					key.zoneRef(),
					key.vehicleType(),
					counters.available,
					counters.reserved,
					counters.inUse,
					counters.lowBattery,
					counters.withdrawn,
					0,
					0,
					0,
					counters.retired,
					total,
					activeFleet));
		}

		items.sort(Comparator.comparing(
				(FleetStateBreakdown breakdown) -> breakdown.zoneId().isPresent()
						? breakdown.zoneId().asNullableValue()
						: "")
				.thenComparing(breakdown -> breakdown.vehicleType().name()));

		return new FleetMart(snapshotAt, generatedAt, items);
	}
}
