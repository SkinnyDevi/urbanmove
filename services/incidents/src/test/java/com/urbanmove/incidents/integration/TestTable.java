package com.urbanmove.incidents.integration;

import static com.urbanmove.incidents.integration.LocalStack.DYNAMO;

import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentReader;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentWriter;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoRelayQueue;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.persistence.PersistencePorts;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Tabla propia de un test, con acceso directo a los elementos guardados. */
record TestTable(String name) {

    static TestTable create() {
        TestTable table = new TestTable(IncidentsTable.DEFAULT_NAME + "-" + UUID.randomUUID());
        new IncidentsTable(DYNAMO, table.name()).createIfMissing();
        return table;
    }

    PersistencePorts ports(Clock clock) {
        return new PersistencePorts(
                new DynamoIncidentReader(DYNAMO, name),
                new DynamoIncidentWriter(DYNAMO, name, clock),
                new DynamoIdempotencyStore(DYNAMO, name),
                new DynamoRelayQueue(DYNAMO, name));
    }

    /** Todos los elementos por clave, para comprobar qué escribió exactamente cada operación. */
    Map<String, Map<String, AttributeValue>> items() {
        Map<String, Map<String, AttributeValue>> items = new HashMap<>();
        DYNAMO.scanPaginator(request -> request.tableName(name).consistentRead(true))
                .items()
                .forEach(item -> items.put(item.get("pk").s(), item));
        return items;
    }

    void overwrite(String key, String attribute, String text) {
        DYNAMO.updateItem(request -> request
                .tableName(name)
                .key(Map.of("pk", AttributeValue.fromS(key)))
                .updateExpression("SET #attribute = :text")
                .expressionAttributeNames(Map.of("#attribute", attribute))
                .expressionAttributeValues(Map.of(":text", AttributeValue.fromS(text))));
    }

    void delete(String key) {
        DYNAMO.deleteItem(request -> request.tableName(name).key(Map.of("pk", AttributeValue.fromS(key))));
    }
}
