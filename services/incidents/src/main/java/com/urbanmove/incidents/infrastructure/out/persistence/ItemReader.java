package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.access.UserId;
import com.urbanmove.incidents.architecture.model.incident.IncidentFilter;
import com.urbanmove.incidents.architecture.ports.out.Lookup;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable.SecondaryIndex;
import com.urbanmove.incidents.infrastructure.out.persistence.ItemKey.KeyLimit;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

/** Lecturas de la tabla: consistentes por clave y eventuales por índice. */
final class ItemReader {

    private final DynamoDbClient dynamo;
    private final String table;

    ItemReader(DynamoDbClient dynamo, String table) {
        this.dynamo = Objects.requireNonNull(dynamo, "dynamo");
        this.table = Objects.requireNonNull(table, "table");
    }

    /** Una clave que DynamoDB no admite no puede estar guardada, así que ni se pregunta. */
    Lookup<Item> find(ItemKey key) {
        if (!key.canExist()) {
            return new Lookup.NotFound<>();
        }
        Map<String, AttributeValue> primaryKey = Item.of(key).values();
        GetItemResponse response = dynamo.getItem(
                request -> request.tableName(table).key(primaryKey).consistentRead(true));
        return response.hasItem() ? new Lookup.Found<>(new Item(response.item())) : new Lookup.NotFound<>();
    }

    /** Recorre los resultados pidiendo cada lote solo cuando hace falta; ninguno si la partición no puede existir. */
    Stream<Item> query(IndexQuery query) {
        if (!query.partition().canExist()) {
            return Stream.empty();
        }
        return dynamo.queryPaginator(query.toRequest(table)).items().stream().map(Item::new);
    }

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

    /** Partición de un índice: incidencias por estado o por usuario, o relés pendientes. */
    record IndexPartition(SecondaryIndex index, String value) {

        static IndexPartition ofState(IncidentFilter.State state) {
            return new IndexPartition(SecondaryIndex.GSI1, "STATUS#" + state.name());
        }

        static IndexPartition ofReporter(UserId userId) {
            return new IndexPartition(SecondaryIndex.GSI2, "USER#" + userId.value());
        }

        static IndexPartition ofPendingRelays() {
            return new IndexPartition(SecondaryIndex.GSI1, "RELAY");
        }

        boolean canExist() {
            return KeyLimit.PARTITION.admits(value);
        }
    }
}
