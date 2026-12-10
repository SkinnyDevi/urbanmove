package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart.ReservationMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Construye dm_reservations correlacionando VehicleReserved con cancelaciones, expiraciones y RideStarted. */
final class ReservationsMartAggregator {

    private record ZoneTypeKey(ZoneId zoneId, VehicleType vehicleType) implements Comparable<ZoneTypeKey> {
        @Override
        public int compareTo(ZoneTypeKey other) {
            int cmp = zoneId.value().compareTo(other.zoneId.value());
            return cmp != 0 ? cmp : vehicleType.name().compareTo(other.vehicleType.name());
        }
    }

    private static final class Accumulator {
        int created;
        int converted;
        int cancelled;
        int expired;
        long totalLeadSeconds;
    }

    List<ReservationsMart> aggregate(
            List<TrustedEvent> sortedEvents,
            Map<String, ReservationRecord> reservations,
            Instant generatedAt) {

        Map<PeriodKey, Map<ZoneTypeKey, Accumulator>> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey pk) -> pk.periodType().name()).thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents) {
            Map<String, Object> payload = event.payload();
            switch (event.eventType()) {
                case "VehicleReserved" -> {
                    String reservationId = PayloadReader.requiredString(payload, "reservationId");
                    VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                    VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
                    UserId userId = PayloadReader.userId(payload, "userId");
                    ZoneId zoneId = PayloadReader.zoneId(payload, "zoneId");

                    reservations.put(reservationId, new ReservationRecord(
                            reservationId, userId, vehicleId, vehicleType, zoneId, event.timestamp()));

                    ZoneTypeKey key = new ZoneTypeKey(zoneId, vehicleType);
                    for (PeriodType pt : PeriodType.values()) {
                        accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), key).created++;
                    }
                }
                case "ReservationCancelled" -> {
                    ZoneTypeKey key = new ZoneTypeKey(
                            PayloadReader.zoneId(payload, "zoneId"),
                            PayloadReader.vehicleType(payload, "vehicleType"));
                    for (PeriodType pt : PeriodType.values()) {
                        accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), key).cancelled++;
                    }
                }
                case "ReservationExpired" -> {
                    ZoneTypeKey key = new ZoneTypeKey(
                            PayloadReader.zoneId(payload, "zoneId"),
                            PayloadReader.vehicleType(payload, "vehicleType"));
                    for (PeriodType pt : PeriodType.values()) {
                        accumulator(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), key).expired++;
                    }
                }
                case "RideStarted" -> {
                    String reservationId = PayloadReader.optionalString(payload, "reservationId");
                    if (reservationId != null) {
                        ReservationRecord record = reservations.get(reservationId);
                        if (record != null) {
                            Instant startedAt = PayloadReader.requiredInstant(payload, "startedAt");
                            long leadSeconds = Math.max(0L, Duration.between(record.reservedAt(), startedAt).getSeconds());
                            ZoneTypeKey key = new ZoneTypeKey(record.zoneId(), record.vehicleType());
                            for (PeriodType pt : PeriodType.values()) {
                                Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(pt, startedAt), key);
                                acc.converted++;
                                acc.totalLeadSeconds += leadSeconds;
                            }
                        }
                    }
                }
                default -> {
                }
            }
        }

        List<ReservationsMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, Map<ZoneTypeKey, Accumulator>> entry : byPeriod.entrySet()) {
            List<ReservationMetrics> items = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<ZoneTypeKey, Accumulator> bucketEntry : entry.getValue().entrySet()) {
                ZoneTypeKey key = bucketEntry.getKey();
                Accumulator acc = bucketEntry.getValue();
                int unused = acc.cancelled + acc.expired;

                double expirationRate = rate(acc.expired, acc.created);
                double cancellationRate = rate(acc.cancelled, acc.created);
                double unusedRate = rate(unused, acc.created);
                double conversionRate = rate(acc.converted, acc.created);
                Double avgLead = acc.converted == 0 ? null : (double) acc.totalLeadSeconds / acc.converted;

                items.add(new ReservationMetrics(
                        key.zoneId(),
                        key.vehicleType(),
                        acc.created,
                        acc.converted,
                        acc.cancelled,
                        acc.expired,
                        unused,
                        expirationRate,
                        cancellationRate,
                        unusedRate,
                        conversionRate,
                        avgLead));
            }
            marts.add(new ReservationsMart(entry.getKey(), generatedAt, items));
        }
        return marts;
    }

    private static double rate(int numerator, int denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return Math.min(1.0, (double) numerator / denominator);
    }

    private static Accumulator accumulator(
            Map<PeriodKey, Map<ZoneTypeKey, Accumulator>> byPeriod,
            PeriodKey periodKey,
            ZoneTypeKey key) {
        return byPeriod
                .computeIfAbsent(periodKey, ignored -> new TreeMap<>())
                .computeIfAbsent(key, ignored -> new Accumulator());
    }
}
