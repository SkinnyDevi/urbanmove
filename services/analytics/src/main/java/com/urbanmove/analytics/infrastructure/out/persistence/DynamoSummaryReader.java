package com.urbanmove.analytics.infrastructure.out.persistence;

import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems.SUMMARY_META_SK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsItems.stringAttr;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.SK;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.ports.out.Lookup;
import com.urbanmove.analytics.architecture.ports.out.persistence.SummaryReader;
import java.util.Map;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Adaptador DynamoDB del puerto `SummaryReader` sobre `urbanmove-analytics`. */
public final class DynamoSummaryReader implements SummaryReader {

    private final DynamoDbClient dynamo;
    private final String tableName;

    public DynamoSummaryReader(DynamoDbClient dynamo, String tableName) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.tableName = Objects.requireNonNull(tableName, "tableName");
    }

    @Override
    public Lookup<AnalyticsSummary> findSummary(PeriodType periodType, PeriodId period) {
        PeriodId resolvedPeriod = period != null
                ? period
                : AnalyticsItems.resolveLatestPeriod(dynamo, tableName, periodType).orElse(null);
        if (resolvedPeriod == null)
            return new Lookup.NotFound<>();

        Map<String, AttributeValue> item = dynamo.getItem(request -> request
                        .tableName(tableName)
                        .key(Map.of(
                                PK, stringAttr(AnalyticsTable.summaryPk(periodType, resolvedPeriod)),
                                SK, stringAttr(SUMMARY_META_SK))))
                .item();
        if (item == null || item.isEmpty())
            return new Lookup.NotFound<>();

        return new Lookup.Found<>(AnalyticsItems.summaryFromItem(item));
    }
}
