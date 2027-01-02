package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIdempotencyStore;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentReader;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIncidentWriter;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoRelayQueue;
import com.urbanmove.incidents.infrastructure.out.persistence.IncidentsTable;
import com.urbanmove.incidents.unit.PersistencePorts;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** DynamoDB de LocalStack, compartido por todos los tests de integración. */
public interface LocalStack {

    int PORT = 4566;
    URI ENDPOINT = startContainer();
    DynamoDbClient DYNAMO = connect();

    private static URI startContainer() {
        GenericContainer<?> container = new GenericContainer<>("localstack/localstack:4.14.0")
                .withEnv("SERVICES", "dynamodb")
                .withExposedPorts(PORT)
                .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));
        container.start();
        return URI.create("http://" + container.getHost() + ":" + container.getMappedPort(PORT));
    }

    /** Con los mismos timeouts que usan los demás servicios: 2 s por intento y 3 s por llamada. */
    private static DynamoDbClient connect() {
        return DynamoDbClient.builder()
                .endpointOverride(ENDPOINT)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .region(Region.US_EAST_1)
                .httpClient(UrlConnectionHttpClient.create())
                .overrideConfiguration(timeouts -> timeouts
                        .apiCallAttemptTimeout(Duration.ofSeconds(2))
                        .apiCallTimeout(Duration.ofSeconds(3)))
                .build();
    }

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

    /** Credenciales `test`, las que admite LocalStack, para el proveedor por defecto del SDK. */
    interface AwsCredentials {

        static void useTestOnes() {
            System.setProperty("aws.accessKeyId", "test");
            System.setProperty("aws.secretAccessKey", "test");
        }
    }
}
