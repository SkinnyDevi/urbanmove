package com.urbanmove.analytics.architecture.fakes;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersPage;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.architecture.ports.out.persistence.UsersMartReader;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Fake en memoria de UsersMartReader con ordenación y paginación por cursor opaco. */
public final class InMemoryUsersMartReader implements UsersMartReader {

    private record Key(PeriodType periodType, PeriodId period) {
    }

    private record Slice(UsersSummary summary, List<UserMetrics> users) {
    }

    private final Map<Key, Slice> store = new HashMap<>();
    private final Instant generatedAt;
    private int callCount;

    public InMemoryUsersMartReader(Instant generatedAt) {
        this.generatedAt = generatedAt;
    }

    public InMemoryUsersMartReader putPeriod(
            PeriodType periodType, PeriodId period, UsersSummary summary, List<UserMetrics> users) {
        store.put(new Key(periodType, period), new Slice(summary, new ArrayList<>(users)));
        return this;
    }

    public int callCount() {
        return callCount;
    }

    @Override
    public UsersPage findUsers(
            PeriodType periodType,
            PeriodId period,
            UserSortField sortBy,
            int limit,
            String cursor) {
        callCount++;
        PeriodId targetPeriod = period != null ? period : latestPeriod(periodType);
        Slice slice = store.get(new Key(periodType, targetPeriod));
        if (slice == null) {
            return new UsersPage(periodType, targetPeriod, generatedAt, UsersSummary.ZERO, List.of(), null);
        }

        List<UserMetrics> sorted = slice.users().stream()
                .sorted(comparatorFor(sortBy).thenComparing(u -> u.userId().value()))
                .toList();

        int offset = cursor == null ? 0 : decodeCursor(cursor);
        if (offset >= sorted.size()) {
            return new UsersPage(periodType, targetPeriod, generatedAt, slice.summary(), List.of(), null);
        }
        int end = Math.min(offset + limit, sorted.size());
        List<UserMetrics> pageItems = sorted.subList(offset, end);
        String nextCursor = end < sorted.size() ? encodeCursor(end) : null;
        return new UsersPage(periodType, targetPeriod, generatedAt, slice.summary(), pageItems, nextCursor);
    }

    private PeriodId latestPeriod(PeriodType periodType) {
        return store.keySet().stream()
                .filter(k -> k.periodType() == periodType)
                .map(Key::period)
                .max(Comparator.comparing(PeriodId::value))
                .orElse(PeriodId.ALL);
    }

    private static Comparator<UserMetrics> comparatorFor(UserSortField sortBy) {
        return switch (sortBy) {
            case RIDES_COUNT -> Comparator.comparingInt(UserMetrics::ridesCount).reversed();
            case CANCELLATIONS_COUNT -> Comparator.comparingInt(UserMetrics::cancellationsCount).reversed();
            case EXPIRATIONS_COUNT -> Comparator.comparingInt(UserMetrics::expirationsCount).reversed();
            case TOTAL_SPEND_EUR -> Comparator.comparingDouble(UserMetrics::totalSpendEur).reversed();
        };
    }

    private static String encodeCursor(int offset) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(("offset=" + offset).getBytes(StandardCharsets.UTF_8));
    }

    private static int decodeCursor(String cursor) {
        String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        return Integer.parseInt(raw.substring("offset=".length()));
    }
}
