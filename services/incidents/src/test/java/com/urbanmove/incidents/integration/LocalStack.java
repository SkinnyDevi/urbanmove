package com.urbanmove.incidents.integration;

import java.net.URI;
import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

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
}
