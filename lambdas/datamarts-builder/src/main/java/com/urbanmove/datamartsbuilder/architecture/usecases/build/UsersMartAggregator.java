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

        void recordActivity(Instant timestamp) {
            if (lastActivityAt == null || timestamp.isAfter(lastActivityAt))
                lastActivityAt = timestamp;
        }

        boolean isActive() {
            return reservations + rides > 0 || sawRideStart;
        }
    }

    List<UsersMart> aggregate(
            List<TrustedEvent> sortedEvents,
            Map<UserId, UserRoleState> userRoles,
            Instant generatedAt) {
        Map<PeriodKey, PeriodBucket> byPeriod = accumulateEvents(sortedEvents, userRoles);
        Map<UserId, UserRole> resolvedRoles = resolveRoles(userRoles);
        return buildUserMarts(byPeriod, resolvedRoles, generatedAt);
    }

    private static Map<PeriodKey, PeriodBucket> accumulateEvents(
            List<TrustedEvent> sortedEvents,
            Map<UserId, UserRoleState> userRoles) {
        Map<PeriodKey, PeriodBucket> byPeriod = new TreeMap<>(
                Comparator.comparing((PeriodKey periodKey) -> periodKey.periodType().name())
                        .thenComparing(PeriodKey::period));

        for (TrustedEvent event : sortedEvents)
            accumulateEvent(event, byPeriod, userRoles);

        return byPeriod;
    }

    private static void accumulateEvent(
            TrustedEvent event,
            Map<PeriodKey, PeriodBucket> byPeriod,
            Map<UserId, UserRoleState> userRoles) {
        Map<String, Object> payload = event.payload();
        switch (event.eventType()) {
            case "UserRegistered" -> recordUserRegistered(event, payload, byPeriod, userRoles);
            case "VehicleReserved" -> recordUserCounter(event, payload, byPeriod, acc -> acc.reservations++);
            case "ReservationCancelled" -> recordUserCounter(event, payload, byPeriod, acc -> acc.cancellations++);
            case "ReservationExpired" -> recordUserCounter(event, payload, byPeriod, acc -> acc.expirations++);
            case "RideStarted" -> recordRideStarted(payload, byPeriod);
            case "RideFinished" -> recordRideFinished(payload, byPeriod);
            default -> {
            }
        }
    }

    private static void recordUserRegistered(
            TrustedEvent event,
            Map<String, Object> payload,
            Map<PeriodKey, PeriodBucket> byPeriod,
            Map<UserId, UserRoleState> userRoles) {
        UserId userId = PayloadReader.userId(payload, "userId");
        UserRole role = PayloadReader.userRole(payload, "role");
        userRoles.put(userId, new UserRoleState(userId, role, event.timestamp()));
        for (PeriodType periodType : PeriodType.values()) {
            PeriodBucket periodBucket = bucket(byPeriod, PeriodKey.forInstant(periodType, event.timestamp()));
            periodBucket.registeredUsers++;
            periodBucket.users.computeIfAbsent(userId, ignored -> new UserAccumulator());
        }
    }

    private static void recordUserCounter(
            TrustedEvent event,
            Map<String, Object> payload,
            Map<PeriodKey, PeriodBucket> byPeriod,
            java.util.function.Consumer<UserAccumulator> updater) {
        UserId userId = PayloadReader.userId(payload, "userId");
        for (PeriodType periodType : PeriodType.values()) {
            UserAccumulator accumulator = userAcc(
                    byPeriod, PeriodKey.forInstant(periodType, event.timestamp()), userId);
            updater.accept(accumulator);
            accumulator.recordActivity(event.timestamp());
        }
    }

    private static void recordRideStarted(Map<String, Object> payload, Map<PeriodKey, PeriodBucket> byPeriod) {
        UserId userId = PayloadReader.userId(payload, "userId");
        Instant startedAt = PayloadReader.requiredInstant(payload, "startedAt");
        for (PeriodType periodType : PeriodType.values()) {
            UserAccumulator accumulator = userAcc(byPeriod, PeriodKey.forInstant(periodType, startedAt), userId);
            accumulator.sawRideStart = true;
            accumulator.recordActivity(startedAt);
        }
    }

    private static void recordRideFinished(Map<String, Object> payload, Map<PeriodKey, PeriodBucket> byPeriod) {
        UserId userId = PayloadReader.userId(payload, "userId");
        Instant finishedAt = PayloadReader.requiredInstant(payload, "finishedAt");
        long durationSeconds = Math.max(0L, PayloadReader.requiredLong(payload, "durationSeconds"));
        Double distanceKm = PayloadReader.optionalDouble(payload, "distanceKm");
        MoneyEur cost = PayloadReader.moneyEur(payload, "preliminaryCost");
        for (PeriodType periodType : PeriodType.values()) {
            UserAccumulator accumulator = userAcc(byPeriod, PeriodKey.forInstant(periodType, finishedAt), userId);
            accumulator.rides++;
            accumulator.totalDurationSeconds += durationSeconds;
            if (distanceKm != null)
                accumulator.totalDistanceKm += distanceKm;
            accumulator.totalSpendEur = accumulator.totalSpendEur.add(cost.amount());
            accumulator.recordActivity(finishedAt);
        }
    }

    private static Map<UserId, UserRole> resolveRoles(Map<UserId, UserRoleState> userRoles) {
        Map<UserId, UserRole> resolvedRoles = new HashMap<>();
        for (Map.Entry<UserId, UserRoleState> entry : userRoles.entrySet())
            resolvedRoles.put(entry.getKey(), entry.getValue().role());
        return resolvedRoles;
    }

    private static List<UsersMart> buildUserMarts(
            Map<PeriodKey, PeriodBucket> byPeriod,
            Map<UserId, UserRole> resolvedRoles,
            Instant generatedAt) {
        List<UsersMart> marts = new ArrayList<>(byPeriod.size());
        for (Map.Entry<PeriodKey, PeriodBucket> entry : byPeriod.entrySet())
            marts.add(buildPeriodMart(entry.getKey(), entry.getValue(), resolvedRoles, generatedAt));
        return marts;
    }

    private static UsersMart buildPeriodMart(
            PeriodKey periodKey,
            PeriodBucket bucket,
            Map<UserId, UserRole> resolvedRoles,
            Instant generatedAt) {
        int activeCount = 0;
        int totalRides = 0;
        int totalCancellations = 0;
        int totalExpirations = 0;
        List<UserMetrics> items = new ArrayList<>(bucket.users.size());

        for (Map.Entry<UserId, UserAccumulator> userEntry : bucket.users.entrySet()) {
            UserId userId = userEntry.getKey();
            UserAccumulator accumulator = userEntry.getValue();
            boolean isActive = accumulator.isActive();
            if (isActive)
                activeCount++;
            totalRides += accumulator.rides;
            totalCancellations += accumulator.cancellations;
            totalExpirations += accumulator.expirations;

            UserRole role = resolvedRoles.getOrDefault(userId, UserRole.USER);
            items.add(new UserMetrics(
                    userId,
                    role,
                    accumulator.reservations,
                    accumulator.cancellations,
                    accumulator.expirations,
                    accumulator.rides,
                    accumulator.totalDurationSeconds,
                    accumulator.totalDistanceKm,
                    accumulator.totalSpendEur.doubleValue(),
                    isActive,
                    accumulator.lastActivityAt));
        }

        UsersSummary summary = new UsersSummary(
                bucket.registeredUsers, activeCount, totalRides, totalCancellations, totalExpirations);
        return new UsersMart(periodKey, generatedAt, summary, items);
    }

    private static PeriodBucket bucket(Map<PeriodKey, PeriodBucket> byPeriod, PeriodKey key) {
        return byPeriod.computeIfAbsent(key, ignored -> new PeriodBucket());
    }

    private static UserAccumulator userAcc(Map<PeriodKey, PeriodBucket> byPeriod, PeriodKey key, UserId userId) {
        return bucket(byPeriod, key).users.computeIfAbsent(userId, ignored -> new UserAccumulator());
    }
}
