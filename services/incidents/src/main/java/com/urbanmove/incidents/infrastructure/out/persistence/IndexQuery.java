package com.urbanmove.incidents.infrastructure.out.persistence;

import java.time.Instant;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

/** Consulta de una partición de un índice; `batchSize` son los elementos que se leen en cada llamada. */
record IndexQuery(
        IndexPartition partition, Expression range, Expression filter, boolean newestFirst, int batchSize) {

    /** Incidencias anteriores a `before`, o todas si está vacío, las más recientes primero. */
    static IndexQuery newestFirst(
            IndexPartition partition, Optional<SortKey> before, Expression filter, int batchSize) {
        Expression range = before
                .map(position -> Expression.lessThan(partition.index().sortKey(), position.text()))
                .orElse(Expression.NONE);
        return new IndexQuery(partition, range, filter, true, batchSize);
    }

    /** Relés vencidos hasta el milisegundo de `now`, incluido, los más antiguos primero. */
    static IndexQuery relaysDue(Instant now, int batchSize) {
        IndexPartition partition = IndexPartition.ofPendingRelays();
        Expression range = Expression.lessThan(partition.index().sortKey(), SortKey.boundAfter(now));
        return new IndexQuery(partition, range, Expression.NONE, false, batchSize);
    }

    QueryRequest toRequest(String table) {
        SecondaryIndex index = partition.index();
        Expression key = Expression.equal(index.partitionKey(), partition.value()).and(range);
        Expression all = key.and(filter);
        QueryRequest.Builder request = QueryRequest.builder()
                .tableName(table)
                .indexName(index.indexName())
                .keyConditionExpression(key.text())
                .expressionAttributeNames(all.names())
                .expressionAttributeValues(all.values())
                .scanIndexForward(!newestFirst)
                .limit(batchSize);
        if (!filter.isNone()) {
            request.filterExpression(filter.text());
        }
        return request.build();
    }
}
