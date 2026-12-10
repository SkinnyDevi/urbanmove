package com.urbanmove.analytics.infrastructure.out.persistence;

import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems.SUMMARY_META_SK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems.USER_SK_PREFIX;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.SK;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import com.urbanmove.analytics.architecture.model.users.UsersPage;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import com.urbanmove.analytics.architecture.ports.out.persistence.UsersMartReader;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `UsersMartReader` sobre `urbanmove-analytics`. */
public final class DynamoUsersMartReader implements UsersMartReader {

    private final DynamoDbClient dynamo;
    private final String tableName;
    private final Clock clock;

    public DynamoUsersMartReader(DynamoDbClient dynamo, String tableName, Clock clock) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public UsersPage findUsers(
            PeriodType periodType, PeriodId period, UserSortField sortBy, int limit, String cursor) {
        PeriodId targetPeriod = period != null
                ? period
                : AnalyticsItems.resolveLatestPeriod(dynamo, tableName, periodType).orElse(PeriodId.ALL);
        List<Map<String, AttributeValue>> rawItems = AnalyticsItems.queryByPk(
                dynamo, tableName, AnalyticsTable.usersPk(periodType, targetPeriod));
        Instant generatedAt = AnalyticsItems.latestGeneratedAt(rawItems, clock.instant()).orElse(clock.instant());

        UsersSummary summary = UsersSummary.ZERO;
        List<UserMetrics> users = new ArrayList<>();
        for (Map<String, AttributeValue> item : rawItems) {
            String sk = AnalyticsItems.optionalString(item, SK).orElse("");
            if (SUMMARY_META_SK.equals(sk)) {
                summary = AnalyticsItems.usersSummaryFromItem(item);
            } else if (sk.startsWith(USER_SK_PREFIX)) {
                users.add(AnalyticsItems.userFromItem(item));
            }
        }

        users.sort(comparatorFor(sortBy).thenComparing(u -> u.userId().value()));

        int offset = cursor == null ? 0 : UserCursor.decode(cursor);
        if (offset >= users.size()) {
            return new UsersPage(periodType, targetPeriod, generatedAt, summary, List.of(), null);
        }
        int end = Math.min(offset + limit, users.size());
        List<UserMetrics> pageItems = users.subList(offset, end);
        String nextCursor = end < users.size() ? UserCursor.encode(end) : null;

        return new UsersPage(periodType, targetPeriod, generatedAt, summary, pageItems, nextCursor);
    }

    private static Comparator<UserMetrics> comparatorFor(UserSortField sortBy) {
        return switch (sortBy) {
            case RIDES_COUNT -> Comparator.comparingInt(UserMetrics::ridesCount).reversed();
            case CANCELLATIONS_COUNT -> Comparator.comparingInt(UserMetrics::cancellationsCount).reversed();
            case EXPIRATIONS_COUNT -> Comparator.comparingInt(UserMetrics::expirationsCount).reversed();
            case TOTAL_SPEND_EUR -> Comparator.comparingDouble(UserMetrics::totalSpendEur).reversed();
        };
    }
}
