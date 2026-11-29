package com.urbanmove.analyticsingestion.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.S3Object;

import com.urbanmove.analyticsingestion.infrastructure.LambdaComponents;
import com.urbanmove.analyticsingestion.infrastructure.LambdaConfig;
import com.urbanmove.analyticsingestion.infrastructure.aws.DedupTable;
import com.urbanmove.analyticsingestion.interfaces.AnalyticsIngestionHandler;

/** Integración de extremo a extremo contra LocalStack (S3 + DynamoDB) usando Testcontainers. */
class LocalStackIngestionIntegrationTest {
    private static final String BUCKET = "urbanmove-datalake";
    private static final String TABLE = "urbanmove-analytics-dedup";
    private static final String REGION = "us-east-1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static GenericContainer<?> localstack;
    private static S3Client s3;
    private static DynamoDbClient dynamo;
    private static AnalyticsIngestionHandler handler;

    @BeforeAll
    static void startLocalStack() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker no disponible; se omite test de integración con LocalStack");

        localstack = new GenericContainer<>("localstack/localstack:4.14.0")
                .withEnv("SERVICES", "s3,dynamodb")
                .withExposedPorts(4566)
                .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));
        localstack.start();

        URI endpoint = URI.create("http://" + localstack.getHost() + ":" + localstack.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        StaticCredentialsProvider creds = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));

        s3 = S3Client.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(creds)
                .region(Region.of(REGION))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
        dynamo = DynamoDbClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(creds)
                .region(Region.of(REGION))
                .build();

        s3.createBucket(r -> r.bucket(BUCKET));
        DedupTable.createIfMissing(dynamo, TABLE);

        LambdaConfig config = new LambdaConfig(
                BUCKET, TABLE, REGION, Optional.of(endpoint), 30,
                Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(5));
        handler = new AnalyticsIngestionHandler(LambdaComponents.create(config));
    }

    @AfterAll
    static void stopLocalStack() {
        if (s3 != null) {
            s3.close();
        }
        if (dynamo != null) {
            dynamo.close();
        }
        if (localstack != null) {
            localstack.stop();
        }
    }

    @Test
    void ingestsUserRegisteredAndVehicleReservedEndToEndIntoS3AndDeduplicatesInDynamoDb() throws Exception {
        UUID userEventId = UUID.randomUUID();
        UUID reservedEventId = UUID.randomUUID();
        String userEvent = exampleWithId("UserRegistered", userEventId);
        String reservedEvent = exampleWithId("VehicleReserved", reservedEventId);

        SQSBatchResponse response = handler.handleRequest(
                batch(userEvent, reservedEvent, reservedEvent),
                new FakeContext());

        assertTrue(response.getBatchItemFailures().isEmpty());

        List<String> userRawKeys = listKeys("raw/year=2026/month=11/day=15/source=identity/");
        assertTrue(userRawKeys.stream().anyMatch(k -> k.endsWith(userEventId + ".jsonl")));
        String rawUserJson = readObject(userRawKeys.stream()
                .filter(k -> k.endsWith(userEventId + ".jsonl")).findFirst().orElseThrow());
        assertTrue(rawUserJson.contains("laura@example.com"));

        List<String> userTrustedKeys = listKeys("trusted/event_type=UserRegistered/year=2026/month=11/day=15/");
        String userTrustedKey = userTrustedKeys.stream()
                .filter(k -> k.endsWith(userEventId + ".jsonl")).findFirst().orElseThrow();
        JsonNode trustedUser = JSON.readTree(readObject(userTrustedKey));
        assertTrue(trustedUser.get("piiPseudonymized").asBoolean());
        assertFalse(trustedUser.get("payload").has("email"));
        assertFalse(trustedUser.get("payload").has("fullName"));
        assertTrue(trustedUser.get("payload").get("emailHash").asText().matches("^[a-f0-9]{64}$"));

        List<String> userCuratedKeys = listKeys("curated/domain=users/events/year=2026/month=11/day=15/");
        String userCuratedKey = userCuratedKeys.stream()
                .filter(k -> k.endsWith(userEventId + ".jsonl")).findFirst().orElseThrow();
        String curatedUserJson = readObject(userCuratedKey);
        assertFalse(curatedUserJson.contains("laura@example.com"));
        assertFalse(curatedUserJson.contains("Laura Santana"));

        long reservedTrustedMatches = listKeys("trusted/event_type=VehicleReserved/year=2026/month=11/day=15/")
                .stream().filter(k -> k.endsWith(reservedEventId + ".jsonl")).count();
        long reservedCuratedMatches = listKeys("curated/domain=reservations/events/year=2026/month=11/day=15/")
                .stream().filter(k -> k.endsWith(reservedEventId + ".jsonl")).count();
        assertEquals(1, reservedTrustedMatches, "el evento duplicado no debe duplicar trusted/");
        assertEquals(1, reservedCuratedMatches, "el evento duplicado no debe duplicar curated/");
    }

    @Test
    void invalidContractEventIsArchivedInRawAndReportedAsBatchFailure() throws Exception {
        UUID invalidEventId = UUID.randomUUID();
        ObjectNode invalid = (ObjectNode) JSON.readTree(exampleWithId("VehicleReserved", invalidEventId));
        invalid.put("source", "urbanmove.rides");

        SQSBatchResponse response = handler.handleRequest(batch(invalid.toString()), new FakeContext());

        assertEquals(1, response.getBatchItemFailures().size());
        assertEquals("msg-0", response.getBatchItemFailures().get(0).getItemIdentifier());

        assertTrue(listKeys("raw/year=2026/month=11/day=15/source=rides/")
                .stream().anyMatch(k -> k.endsWith(invalidEventId + ".jsonl")));
        assertFalse(listKeys("trusted/").stream().anyMatch(k -> k.contains(invalidEventId.toString())));
        assertFalse(listKeys("curated/").stream().anyMatch(k -> k.contains(invalidEventId.toString())));
    }

    private static List<String> listKeys(String prefix) {
        return s3.listObjectsV2(r -> r.bucket(BUCKET).prefix(prefix))
                .contents().stream().map(S3Object::key).toList();
    }

    private static String readObject(String key) {
        return s3.getObjectAsBytes(r -> r.bucket(BUCKET).key(key)).asString(StandardCharsets.UTF_8);
    }

    private static String exampleWithId(String eventType, UUID eventId) throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(dir.resolve("docs/contracts/asyncapi/examples"))) {
            dir = dir.getParent();
        }
        ObjectNode node = (ObjectNode) JSON.readTree(
                dir.resolve("docs/contracts/asyncapi/examples/" + eventType + ".json").toFile());
        node.put("eventId", eventId.toString());
        return node.toString();
    }

    private static SQSEvent batch(String... bodies) {
        SQSEvent event = new SQSEvent();
        List<SQSEvent.SQSMessage> messages = new ArrayList<>();
        for (int i = 0; i < bodies.length; i++) {
            SQSEvent.SQSMessage message = new SQSEvent.SQSMessage();
            message.setMessageId("msg-" + i);
            message.setBody(bodies[i]);
            messages.add(message);
        }
        event.setRecords(messages);
        return event;
    }

    private static final class FakeContext implements Context {
        public String getAwsRequestId() { return "req-it"; }
        public String getLogGroupName() { return "/aws/lambda/analytics-ingestion"; }
        public String getLogStreamName() { return "integration"; }
        public String getFunctionName() { return "analytics-ingestion"; }
        public String getFunctionVersion() { return "$LATEST"; }
        public String getInvokedFunctionArn() { return "arn:aws:lambda:us-east-1:000000000000:function:analytics-ingestion"; }
        public CognitoIdentity getIdentity() { return null; }
        public ClientContext getClientContext() { return null; }
        public int getRemainingTimeInMillis() { return 60_000; }
        public int getMemoryLimitInMB() { return 256; }
        public LambdaLogger getLogger() { return null; }
    }
}
