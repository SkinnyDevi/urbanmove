package com.urbanmove.incidents.infrastructure.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.infrastructure.http.BrokenServer;
import com.urbanmove.incidents.integration.LocalStack.AwsCredentials;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/** Cliente de DynamoDB con los tiempos que limitan cada llamada. */
class AwsClientsTest {

    @BeforeEach
    void useTestCredentials() {
        AwsCredentials.useTestOnes();
    }

    @Test
    void aSilentDynamoDbIsAbandonedInThreeSecondsWithOneRetry() throws Exception {
        try (BrokenServer silent = new BrokenServer("", BrokenServer.Ending.SILENCE);
                DynamoDbClient dynamo = clientOf(Optional.of(silent.url().base()))) {
            long start = System.nanoTime();
            assertThrows(SdkException.class, dynamo::listTables);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(elapsed.compareTo(Duration.ofSeconds(2)) > 0, elapsed::toString);
            assertTrue(elapsed.compareTo(Duration.ofMillis(3_800)) < 0, elapsed::toString);
            assertEquals(2, silent.requests());
            assertTrue(silent.clientClosed(2));
        }
    }

    @Test
    void theRegionAndTheRealEndpointAreUsedByDefault() {
        try (DynamoDbClient dynamo = clientOf(Optional.empty())) {
            assertEquals("eu-west-1", dynamo.serviceClientConfiguration().region().id());
            assertEquals(Optional.empty(), dynamo.serviceClientConfiguration().endpointOverride());
        }
    }

    private static DynamoDbClient clientOf(Optional<URI> endpoint) {
        return new AwsClients("eu-west-1", endpoint).dynamoDb();
    }
}
