package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.BalanceStatus;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandGrain;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandSlot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandThresholds;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Construye dm_demand en ambos granos (ZONE_HOUR_TYPE y ZONE_HOUR) con paridad exacta frente al simulador. */
final class DemandMartAggregator {

    private static final DemandThresholds THRESHOLDS = DemandThresholds.DEFAULT;

    record DemandPair(DemandMart byType, DemandMart zoneHourRollup) {
    }

    private record ZoneTypeKey(ZoneId zoneId, VehicleType vehicleType) implements Comparable<ZoneTypeKey> {
        @Override
        public int compareTo(ZoneTypeKey other) {
            int cmp = zoneId.value().compareTo(other.zoneId.value());
            return cmp != 0 ? cmp : vehicleType.name().compareTo(other.vehicleType.name());
        }
    }

    private record HourZoneTypeKey(Instant hourStart, ZoneId zoneId, VehicleType vehicleType) {
    }

    private static final class SignalCounts {
        int reservations;
        int directRides;

        int totalSignals() {
            return reservations + directRides;
        }
    }

    DemandPair aggregate(
            List<TrustedEvent> sortedEvents,
            Map<VehicleId, VehicleTracker> initialVehicles,
            Instant generatedAt) {
        if (sortedEvents.isEmpty()) {
            return new DemandPair(
                    new DemandMart(DemandGrain.ZONE_HOUR_TYPE, generatedAt, THRESHOLDS, List.of()),
                    new DemandMart(DemandGrain.ZONE_HOUR, generatedAt, THRESHOLDS, List.of()));
        }

        Instant firstOperationalHour = null;
        Instant lastOperationalHour = null;
        Instant firstAnyHour = sortedEvents.getFirst().timestamp().truncatedTo(ChronoUnit.HOURS);
        Instant lastAnyHour = sortedEvents.getLast().timestamp().truncatedTo(ChronoUnit.HOURS);

        Set<ZoneId> knownZones = new TreeSet<>(Comparator.comparing(ZoneId::value));
        Set<ZoneTypeKey> knownZoneTypes = new TreeSet<>();
        Map<HourZoneTypeKey, SignalCounts> signals = new HashMap<>();

        for (VehicleTracker tracker : initialVehicles.values()) {
            if (tracker.lastKnownZone() instanceof ZoneId zoneId) {
                knownZones.add(zoneId);
                knownZoneTypes.add(new ZoneTypeKey(zoneId, tracker.vehicleType()));
            }
        }

        for (TrustedEvent event : sortedEvents) {
            Instant hour = event.timestamp().truncatedTo(ChronoUnit.HOURS);
            if (!isSetupEvent(event.eventType())) {
                if (firstOperationalHour == null || hour.isBefore(firstOperationalHour)) {
                    firstOperationalHour = hour;
                }
                if (lastOperationalHour == null || hour.isAfter(lastOperationalHour)) {
                    lastOperationalHour = hour;
                }
            }
			
            collectZonesAndSignals(event, hour, knownZones, knownZoneTypes, signals);
        }

        Instant startHour = firstOperationalHour != null ? firstOperationalHour : firstAnyHour;
        Instant endHour = lastOperationalHour != null ? lastOperationalHour : lastAnyHour;

        Map<VehicleId, VehicleTracker> fleet = new LinkedHashMap<>(initialVehicles);
        int cursor = 0;
        while (cursor < sortedEvents.size() && sortedEvents.get(cursor).timestamp().isBefore(startHour)) {
            FleetStateReplayer.apply(fleet, sortedEvents.get(cursor));
            cursor++;
        }

        List<DemandSlot> byTypeSlots = new ArrayList<>();
        List<DemandSlot> rollupSlots = new ArrayList<>();

        for (Instant hourStart = startHour; !hourStart.isAfter(endHour); hourStart = hourStart.plus(1, ChronoUnit.HOURS)) {
            Instant hourEnd = hourStart.plus(1, ChronoUnit.HOURS);
            while (cursor < sortedEvents.size() && sortedEvents.get(cursor).timestamp().isBefore(hourEnd)) {
                FleetStateReplayer.apply(fleet, sortedEvents.get(cursor));
                cursor++;
            }

            Map<ZoneTypeKey, Integer> availableByType = countAvailableByZoneType(fleet);
            Map<ZoneId, Integer> availableByZone = new HashMap<>();
            Map<ZoneId, Integer> resByZone = new HashMap<>();
            Map<ZoneId, Integer> directByZone = new HashMap<>();

            for (ZoneTypeKey zt : knownZoneTypes) {
                int available = availableByType.getOrDefault(zt, 0);
                SignalCounts counts = signals.get(new HourZoneTypeKey(hourStart, zt.zoneId(), zt.vehicleType()));
                int resCount = counts == null ? 0 : counts.reservations;
                int directCount = counts == null ? 0 : counts.directRides;

                byTypeSlots.add(buildSlot(
                        hourStart, hourEnd, zt.zoneId(), zt.vehicleType(), available, resCount, directCount));

                availableByZone.merge(zt.zoneId(), available, Integer::sum);
                resByZone.merge(zt.zoneId(), resCount, Integer::sum);
                directByZone.merge(zt.zoneId(), directCount, Integer::sum);
            }

            for (ZoneId zoneId : knownZones) {
                int available = availableByZone.getOrDefault(zoneId, 0);
                int resCount = resByZone.getOrDefault(zoneId, 0);
                int directCount = directByZone.getOrDefault(zoneId, 0);
                rollupSlots.add(buildSlot(
                        hourStart, hourEnd, zoneId, null, available, resCount, directCount));
            }
        }

        return new DemandPair(
                new DemandMart(DemandGrain.ZONE_HOUR_TYPE, generatedAt, THRESHOLDS, byTypeSlots),
                new DemandMart(DemandGrain.ZONE_HOUR, generatedAt, THRESHOLDS, rollupSlots));
    }

    private static boolean isSetupEvent(String eventType) {
        return "VehiclePurchased".equals(eventType) || "UserRegistered".equals(eventType);
    }

    private static void collectZonesAndSignals(
            TrustedEvent event,
            Instant hour,
            Set<ZoneId> knownZones,
            Set<ZoneTypeKey> knownZoneTypes,
            Map<HourZoneTypeKey, SignalCounts> signals) {
        Map<String, Object> payload = event.payload();
        switch (event.eventType()) {
            case "VehiclePurchased" -> {
                ZoneId zoneId = PayloadReader.zoneId(payload, "initialZoneId");
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                knownZones.add(zoneId);
                knownZoneTypes.add(new ZoneTypeKey(zoneId, type));
            }
            case "VehicleReserved" -> {
                ZoneId zoneId = PayloadReader.zoneId(payload, "zoneId");
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                knownZones.add(zoneId);
                knownZoneTypes.add(new ZoneTypeKey(zoneId, type));
                signals.computeIfAbsent(new HourZoneTypeKey(hour, zoneId, type), ignored -> new SignalCounts())
                        .reservations++;
            }
            case "RideStarted" -> {
                ZoneId zoneId = PayloadReader.zoneId(payload, "originZoneId");
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                knownZones.add(zoneId);
                knownZoneTypes.add(new ZoneTypeKey(zoneId, type));
                if (PayloadReader.optionalString(payload, "reservationId") == null) {
                    signals.computeIfAbsent(new HourZoneTypeKey(hour, zoneId, type), ignored -> new SignalCounts())
                            .directRides++;
                }
            }
            case "RideFinished" -> {
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                ZoneId origin = PayloadReader.zoneId(payload, "originZoneId");
                ZoneId destination = PayloadReader.zoneId(payload, "destinationZoneId");
                knownZones.add(origin);
                knownZones.add(destination);
                knownZoneTypes.add(new ZoneTypeKey(origin, type));
                knownZoneTypes.add(new ZoneTypeKey(destination, type));
            }
            case "ReservationCancelled", "ReservationExpired", "VehicleBatteryLow",
                    "VehicleWithdrawnForMaintenance", "VehicleReturnedToService" -> {
                ZoneId zoneId = PayloadReader.zoneId(payload, "zoneId");
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                knownZones.add(zoneId);
                knownZoneTypes.add(new ZoneTypeKey(zoneId, type));
            }
            case "RelocationOrderCompleted" -> {
                VehicleType type = PayloadReader.vehicleType(payload, "vehicleType");
                ZoneId src = PayloadReader.zoneId(payload, "sourceZoneId");
                ZoneId dst = PayloadReader.zoneId(payload, "targetZoneId");
                knownZones.add(src);
                knownZones.add(dst);
                knownZoneTypes.add(new ZoneTypeKey(src, type));
                knownZoneTypes.add(new ZoneTypeKey(dst, type));
            }
            default -> {
            }
        }
    }

    private static Map<ZoneTypeKey, Integer> countAvailableByZoneType(Map<VehicleId, VehicleTracker> fleet) {
        Map<ZoneTypeKey, Integer> counts = new HashMap<>();
        for (VehicleTracker tracker : fleet.values()) {
            if (tracker.state() == VehicleState.AVAILABLE && tracker.lastKnownZone() instanceof ZoneId zoneId) {
                counts.merge(new ZoneTypeKey(zoneId, tracker.vehicleType()), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static DemandSlot buildSlot(
            Instant start,
            Instant end,
            ZoneId zoneId,
            VehicleType vehicleType,
            int availableAtEnd,
            int reservationsCount,
            int directRidesCount) {
        int demandSignals = reservationsCount + directRidesCount;
        boolean hotspot = availableAtEnd < THRESHOLDS.hotspotMaxAvailable()
                && demandSignals > THRESHOLDS.hotspotMinSignals();

        BalanceStatus status;
        int deficitAmount = 0;
        int surplusAmount = 0;
        if (hotspot) {
            status = BalanceStatus.DEFICIT;
            deficitAmount = THRESHOLDS.hotspotMaxAvailable() - availableAtEnd;
        } else if (availableAtEnd >= THRESHOLDS.surplusMinAvailable()) {
            status = BalanceStatus.SURPLUS;
            surplusAmount = availableAtEnd - THRESHOLDS.surplusMinAvailable();
        } else {
            status = BalanceStatus.BALANCED;
        }

        return new DemandSlot(
                start,
                end,
                zoneId,
                vehicleType,
                availableAtEnd,
                demandSignals,
                reservationsCount,
                directRidesCount,
                hotspot,
                status,
                deficitAmount,
                surplusAmount);
    }
}
