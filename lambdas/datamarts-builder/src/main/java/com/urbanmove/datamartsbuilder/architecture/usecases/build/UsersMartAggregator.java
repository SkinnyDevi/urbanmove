package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.MoneyEur;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart.UserMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart.UsersSummary;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Construye dm_users por periodo sin PII (reconciliando roles si UserRegistered llega después de la actividad). */
final class UsersMartAggregator {

    private static final class PeriodBucket {
        int registeredUsers;
        final Map<UserId, UserAccumulator> users = new TreeMap<>(Comparator.comparing(UserId::value));
    }

    private static final class UserAccumulator {
        int reservations;
        int cancellations;
        int expirations;
        int rides;
        boolean sawRideStart;
        long totalDurationSeconds;
        double totalDistanceKm;
        BigDecimal totalSpendEur = BigDecimal.ZERO;
        Instant lastActivityAt;

        void recordActivity(Instant at) {
            if (lastActivityAt == null || at.isAfter(lastActivityAt)) {
                lastActivityAt = at;
            }
        }

        boolean isActive() {
            return reservations + rides > 0 || sawRideStart;
        }
    }

    List<UsersMart> aggregate(
            List<TrustedEvent> sortedEvents,
            Map<UserId, UserRoleState> userRoles,
            Instant generatedAt) {

        Map<PeriodKey, PeriodBucket> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey pk) -> pk.periodType().name()).thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents) {
            Map<String, Object> payload = event.payload();
            switch (event.eventType()) {
                case "UserRegistered" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    UserRole role = PayloadReader.userRole(payload, "role");
                    userRoles.put(userId, new UserRoleState(userId, role, event.timestamp()));
                    for (PeriodType pt : PeriodType.values()) {
                        PeriodBucket bucket = bucket(byPeriod, PeriodKey.forInstant(pt, event.timestamp()));
                        bucket.registeredUsers++;
                        bucket.users.computeIfAbsent(userId, ignored -> new UserAccumulator());
                    }
                }
                case "VehicleReserved" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    for (PeriodType pt : PeriodType.values()) {
                        UserAccumulator acc = userAcc(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), userId);
                        acc.reservations++;
                        acc.recordActivity(event.timestamp());
                    }
                }
                case "ReservationCancelled" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    for (PeriodType pt : PeriodType.values()) {
                        UserAccumulator acc = userAcc(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), userId);
                        acc.cancellations++;
                        acc.recordActivity(event.timestamp());
                    }
                }
                case "ReservationExpired" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    for (PeriodType pt : PeriodType.values()) {
                        UserAccumulator acc = userAcc(byPeriod, PeriodKey.forInstant(pt, event.timestamp()), userId);
                        acc.expirations++;
                        acc.recordActivity(event.timestamp());
                    }
                }
                case "RideStarted" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    Instant startedAt = PayloadReader.requiredInstant(payload, "startedAt");
                    for (PeriodType pt : PeriodType.values()) {
                        UserAccumulator acc = userAcc(byPeriod, PeriodKey.forInstant(pt, startedAt), userId);
                        acc.sawRideStart = true;
                        acc.recordActivity(startedAt);
                    }
                }
                case "RideFinished" -> {
                    UserId userId = PayloadReader.userId(payload, "userId");
                    Instant finishedAt = PayloadReader.requiredInstant(payload, "finishedAt");
                    long durationSeconds = Math.max(0L, PayloadReader.requiredLong(payload, "durationSeconds"));
                    Double distanceKm = PayloadReader.optionalDouble(payload, "distanceKm");
                    MoneyEur cost = PayloadReader.moneyEur(payload, "preliminaryCost");
                    for (PeriodType pt : PeriodType.values()) {
                        UserAccumulator acc = userAcc(byPeriod, PeriodKey.forInstant(pt, finishedAt), userId);
                        acc.rides++;
                        acc.totalDurationSeconds += durationSeconds;
                        if (distanceKm != null) {
                            acc.totalDistanceKm += distanceKm;
                        }
                        acc.totalSpendEur = acc.totalSpendEur.add(cost.amount());
                        acc.recordActivity(finishedAt);
                    }
                }
                default -> {
                }
            }
        }

        Map<UserId, UserRole> resolvedRoles = new HashMap<>();
        for (Map.Entry<UserId, UserRoleState> e : userRoles.entrySet()) {
            resolvedRoles.put(e.getKey(), e.getValue().role());
        }

        List<UsersMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, PeriodBucket> entry : byPeriod.entrySet()) {
            PeriodBucket bucket = entry.getValue();
            int activeCount = 0;
            int totalRides = 0;
            int totalCancellations = 0;
            int totalExpirations = 0;
            List<UserMetrics> items = new ArrayList<>(bucket.users.size());

            for (Map.Entry<UserId, UserAccumulator> userEntry : bucket.users.entrySet()) {
                UserId userId = userEntry.getKey();
                UserAccumulator acc = userEntry.getValue();
                boolean isActive = acc.isActive();
                if (isActive) {
                    activeCount++;
                }
                totalRides += acc.rides;
                totalCancellations += acc.cancellations;
                totalExpirations += acc.expirations;

                UserRole role = resolvedRoles.getOrDefault(userId, UserRole.USER);
                items.add(new UserMetrics(
                        userId,
                        role,
                        acc.reservations,
                        acc.cancellations,
                        acc.expirations,
                        acc.rides,
                        acc.totalDurationSeconds,
                        acc.totalDistanceKm,
                        acc.totalSpendEur.doubleValue(),
                        isActive,
                        acc.lastActivityAt));
            }

            UsersSummary summary = new UsersSummary(
                    bucket.registeredUsers,
                    activeCount,
                    totalRides,
                    totalCancellations,
                    totalExpirations);
            marts.add(new UsersMart(entry.getKey(), generatedAt, summary, items));
        }
        return marts;
    }

    private static PeriodBucket bucket(Map<PeriodKey, PeriodBucket> byPeriod, PeriodKey key) {
        return byPeriod.computeIfAbsent(key, ignored -> new PeriodBucket());
    }

    private static UserAccumulator userAcc(Map<PeriodKey, PeriodBucket> byPeriod, PeriodKey key, UserId userId) {
        return bucket(byPeriod, key).users.computeIfAbsent(userId, ignored -> new UserAccumulator());
    }
}
