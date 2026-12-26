package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.MoneyEur;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TimeSlot;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart.RideMetrics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Construye dm_rides (matriz origen-destino, duración media y coste medio por franja horaria UTC). */
final class RidesMartAggregator {

    private record OdSlotKey(
            ZoneId originZoneId,
            ZoneId destinationZoneId,
            String timeSlotLabel,
            VehicleType vehicleType) implements Comparable<OdSlotKey> {
        @Override
        public int compareTo(OdSlotKey other) {
            int cmp = originZoneId.value().compareTo(other.originZoneId.value());
            if (cmp != 0)
                return cmp;
            cmp = destinationZoneId.value().compareTo(other.destinationZoneId.value());
            if (cmp != 0)
                return cmp;
            cmp = timeSlotLabel.compareTo(other.timeSlotLabel);
            return cmp != 0 ? cmp : vehicleType.name().compareTo(other.vehicleType.name());
        }
    }

    private static final class Accumulator {
        int ridesCount;
        long totalDurationSeconds;
        double totalDistanceKm;
        int distanceSamples;
        BigDecimal totalRevenueEur = BigDecimal.ZERO;
    }

    List<RidesMart> aggregate(List<TrustedEvent> sortedEvents, Instant generatedAt) {
        Map<PeriodKey, Map<OdSlotKey, Accumulator>> byPeriod = accumulateRideEvents(sortedEvents);
        return buildRidesMarts(byPeriod, generatedAt);
    }

    private static Map<PeriodKey, Map<OdSlotKey, Accumulator>> accumulateRideEvents(List<TrustedEvent> sortedEvents) {
        Map<PeriodKey, Map<OdSlotKey, Accumulator>> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey periodKey) -> periodKey.periodType().name())
                        .thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents) {
            if (!"RideFinished".equals(event.eventType()))
                continue;
            accumulateRideFinished(event.payload(), byPeriod);
        }
        return byPeriod;
    }

    private static void accumulateRideFinished(
            Map<String, Object> payload,
            Map<PeriodKey, Map<OdSlotKey, Accumulator>> byPeriod) {
        ZoneId origin = PayloadReader.zoneId(payload, "originZoneId");
        ZoneId destination = PayloadReader.zoneId(payload, "destinationZoneId");
        VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
        Instant startedAt = PayloadReader.requiredInstant(payload, "startedAt");
        Instant finishedAt = PayloadReader.requiredInstant(payload, "finishedAt");
        long durationSeconds = Math.max(0L, PayloadReader.requiredLong(payload, "durationSeconds"));
        Double distanceKm = PayloadReader.optionalDouble(payload, "distanceKm");
        MoneyEur cost = PayloadReader.moneyEur(payload, "preliminaryCost");

        String slotLabel = TimeSlot.from(startedAt).timeSlotLabel();
        OdSlotKey key = new OdSlotKey(origin, destination, slotLabel, vehicleType);

        for (PeriodType periodType : PeriodType.values()) {
            Accumulator acc = byPeriod
                    .computeIfAbsent(PeriodKey.forInstant(periodType, finishedAt), ignored -> new TreeMap<>())
                    .computeIfAbsent(key, ignored -> new Accumulator());
            acc.ridesCount++;
            acc.totalDurationSeconds += durationSeconds;
            if (distanceKm != null) {
                acc.totalDistanceKm += distanceKm;
                acc.distanceSamples++;
            }
            acc.totalRevenueEur = acc.totalRevenueEur.add(cost.amount());
        }
    }

    private static List<RidesMart> buildRidesMarts(
            Map<PeriodKey, Map<OdSlotKey, Accumulator>> byPeriod,
            Instant generatedAt) {
        List<RidesMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, Map<OdSlotKey, Accumulator>> entry : byPeriod.entrySet()) {
            List<RideMetrics> items = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<OdSlotKey, Accumulator> bucketEntry : entry.getValue().entrySet())
                items.add(toRideMetrics(bucketEntry.getKey(), bucketEntry.getValue()));
            marts.add(new RidesMart(entry.getKey(), generatedAt, items));
        }
        return marts;
    }

    private static RideMetrics toRideMetrics(OdSlotKey key, Accumulator acc) {
        double avgDurationSeconds = (double) acc.totalDurationSeconds / acc.ridesCount;
        double avgDurationMinutes = avgDurationSeconds / 60.0;
        Double totalDistanceKm = acc.distanceSamples == 0 ? null : acc.totalDistanceKm;
        Double avgDistanceKm = acc.distanceSamples == 0 ? null : acc.totalDistanceKm / acc.distanceSamples;
        double totalRevenue = acc.totalRevenueEur.doubleValue();
        double avgCost = totalRevenue / acc.ridesCount;

        return new RideMetrics(
                key.originZoneId(),
                key.destinationZoneId(),
                key.vehicleType(),
                key.timeSlotLabel(),
                acc.ridesCount,
                acc.totalDurationSeconds,
                avgDurationSeconds,
                avgDurationMinutes,
                totalDistanceKm,
                avgDistanceKm,
                totalRevenue,
                avgCost);
    }
}
