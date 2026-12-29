package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.ports.out.Lookup;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;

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
}
