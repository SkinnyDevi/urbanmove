package com.urbanmove.relocationengine.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.infrastructure.config.LambdaComponents;
import com.urbanmove.relocationengine.infrastructure.config.LambdaConfig;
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
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LocalStack Testcontainers integration test verifying DynamoDB demand reads, SNS fan-out with
 * filter policy and raw delivery to SQS, idempotency claims, and {@code forceRepublish}.
 */
final class LocalStackRelocationIntegrationTest {

    private static final String TABLE_NAME = "urbanmove-analytics";
    private static final String REGION = "us-east-1";
    private static final String HOUR_START = "2026-11-16T07:00:00.000Z";
    private static final String HOUR_END = "2026-11-16T08:00:00.000Z";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper().findAndRegisterModules();

    private static GenericContainer<?> localstack;
    private static DynamoDbClient dynamoDbClient;
    private static SnsClient snsClient;
    private static SqsClient sqsClient;
    private static LambdaComponents components;
    private static String relocationQueueUrl;

    @BeforeAll
    static void startLocalStack() {
        Assumptions.assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker unavailable; skipping LocalStack integration test");

        localstack = new GenericContainer<>("localstack/localstack:4.14.0")
                .withEnv("SERVICES", "dynamodb,sns,sqs")
                .withExposedPorts(4566)
                .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));
        localstack.start();

        URI endpoint = URI.create("http://" + localstack.getHost() + ":" + localstack.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create("test", "test"));

        dynamoDbClient = DynamoDbClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(credentials)
                .region(Region.of(REGION))
                .build();
        snsClient = SnsClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(credentials)
                .region(Region.of(REGION))
                .build();
        sqsClient = SqsClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(credentials)
                .region(Region.of(REGION))
                .build();

        createAnalyticsTable(dynamoDbClient);
        String topicArn = snsClient.createTopic(request -> request.name("urbanmove-domain-events")).topicArn();
        relocationQueueUrl = sqsClient.createQueue(request -> request.queueName("relocation-queue")).queueUrl();
        String queueArn = sqsClient.getQueueAttributes(request -> request
                        .queueUrl(relocationQueueUrl)
                        .attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes()
                .get(QueueAttributeName.QUEUE_ARN);

        snsClient.subscribe(request -> request
                .topicArn(topicArn)
                .protocol("sqs")
                .endpoint(queueArn)
                .attributes(Map.of(
                        "RawMessageDelivery", "true",
                        "FilterPolicy", "{\"eventType\":[\"DemandHotspotDetected\"]}")));

        seedDemandSnapshot();

        LambdaConfig config = new LambdaConfig(
                TABLE_NAME,
                topicArn,
                REGION,
                Optional.of(endpoint),
                RelocationStrategyType.THRESHOLD_RULE,
                7,
                3,
                30,
                Duration.ofMillis(2000),
                Duration.ofMillis(3000));
        components = LambdaComponents.create(config);
    }

    @AfterAll
    static void stopLocalStack() {
        if (components != null)
            components.close();
        if (sqsClient != null)
            sqsClient.close();
        if (snsClient != null)
            snsClient.close();
        if (dynamoDbClient != null)
            dynamoDbClient.close();
        if (localstack != null)
            localstack.stop();
    }

    @Test
    void publishesOnceEnforcesIdempotencyAndSupportsForceRepublish() throws IOException {
        Map<String, Object> firstResponse = components.handler().handleRequest(
                Map.of("correlationId", "corr-run-1"), null);
        assertEquals("OK", firstResponse.get("status"));
        assertEquals(2, firstResponse.get("slotsEvaluated"));
        assertEquals(1, firstResponse.get("hotspotsDetected"));
        assertEquals(1, firstResponse.get("proposalsPublished"));
        assertEquals(0, firstResponse.get("duplicatesSkipped"));

        List<Message> firstMessages = receiveAndDeleteAll();
        assertEquals(1, firstMessages.size());
        JsonNode firstEnvelope = OBJECT_MAPPER.readTree(firstMessages.getFirst().body());
        assertEquals("DemandHotspotDetected", firstEnvelope.get("eventType").asText());
        assertEquals("urbanmove.relocation-engine", firstEnvelope.get("source").asText());
        assertEquals("corr-run-1", firstEnvelope.get("correlationId").asText());
        assertEquals("tafira", firstEnvelope.get("payload").get("zoneId").asText());
        assertEquals("las-canteras", firstEnvelope.get("payload").get("suggestedSourceZoneId").asText());
        assertEquals(5, firstEnvelope.get("payload").get("suggestedQuantity").asInt());

        Map<String, Object> secondResponse = components.handler().handleRequest(
                Map.of("correlationId", "corr-run-2"), null);
        assertEquals(0, secondResponse.get("proposalsPublished"));
        assertEquals(1, secondResponse.get("duplicatesSkipped"));
        assertTrue(receiveAndDeleteAll().isEmpty());

        Map<String, Object> forcedResponse = components.handler().handleRequest(
                Map.of(
                        "hourStart", HOUR_START,
                        "forceRepublish", true,
                        "correlationId", "corr-run-3"),
                null);
        assertEquals(1, forcedResponse.get("proposalsPublished"));
        assertEquals(0, forcedResponse.get("duplicatesSkipped"));

        List<Message> forcedMessages = receiveAndDeleteAll();
        assertEquals(1, forcedMessages.size());
        JsonNode forcedEnvelope = OBJECT_MAPPER.readTree(forcedMessages.getFirst().body());
        assertEquals("corr-run-3", forcedEnvelope.get("correlationId").asText());
    }

    private static List<Message> receiveAndDeleteAll() {
        List<Message> messages = sqsClient.receiveMessage(request -> request
                .queueUrl(relocationQueueUrl)
                .maxNumberOfMessages(10)
                .waitTimeSeconds(2)).messages();
        for (Message message : messages)
            sqsClient.deleteMessage(request -> request
                    .queueUrl(relocationQueueUrl)
                    .receiptHandle(message.receiptHandle()));
        return messages;
    }

    private static void seedDemandSnapshot() {
        putDemandItem("ZONE#tafira#TYPE#SCOOTER", "ZONE_HOUR_TYPE", "tafira", "SCOOTER", 2, 14, true, "DEFICIT");
        putDemandItem("ZONE#las-canteras#TYPE#SCOOTER", "ZONE_HOUR_TYPE", "las-canteras", "SCOOTER", 10, 2, false, "SURPLUS");
        putDemandItem("ZONE#tafira#ALL", "ZONE_HOUR", "tafira", null, 2, 14, true, "DEFICIT");
    }

    private static void putDemandItem(
            String sortKey,
            String grain,
            String zoneId,
            String vehicleType,
            int availableAtEnd,
            int demandSignals,
            boolean hotspot,
            String balanceStatus) {
        Map<String, AttributeValue> item = new LinkedHashMap<>();
        item.put("pk", AttributeValue.fromS("DM_DEMAND#HOUR#" + HOUR_START));
        item.put("sk", AttributeValue.fromS(sortKey));
        item.put("grain", AttributeValue.fromS(grain));
        item.put("timeSlotStart", AttributeValue.fromS(HOUR_START));
        item.put("timeSlotEnd", AttributeValue.fromS(HOUR_END));
        item.put("zoneId", AttributeValue.fromS(zoneId));
        if (vehicleType != null)
            item.put("vehicleType", AttributeValue.fromS(vehicleType));
        item.put("availableAtEnd", AttributeValue.fromN(Integer.toString(availableAtEnd)));
        item.put("demandSignals", AttributeValue.fromN(Integer.toString(demandSignals)));
        item.put("reservationsCount", AttributeValue.fromN(Integer.toString(demandSignals)));
        item.put("directRidesCount", AttributeValue.fromN("0"));
        item.put("hotspot", AttributeValue.fromBool(hotspot));
        item.put("balanceStatus", AttributeValue.fromS(balanceStatus));
        item.put("hotspotMaxAvailable", AttributeValue.fromN("3"));
        item.put("hotspotMinSignals", AttributeValue.fromN("10"));
        item.put("surplusMinAvailable", AttributeValue.fromN("6"));
        item.put("generatedAt", AttributeValue.fromS(HOUR_END));
        dynamoDbClient.putItem(request -> request.tableName(TABLE_NAME).item(item));
    }

    private static void createAnalyticsTable(DynamoDbClient client) {
        client.createTable(request -> request
                .tableName(TABLE_NAME)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(
                        AttributeDefinition.builder().attributeName("pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("sk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("gsi1pk").attributeType(ScalarAttributeType.S).build(),
                        AttributeDefinition.builder().attributeName("gsi1sk").attributeType(ScalarAttributeType.S).build())
                .keySchema(
                        KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build(),
                        KeySchemaElement.builder().attributeName("sk").keyType(KeyType.RANGE).build())
                .globalSecondaryIndexes(GlobalSecondaryIndex.builder()
                        .indexName("gsi1")
                        .keySchema(
                                KeySchemaElement.builder().attributeName("gsi1pk").keyType(KeyType.HASH).build(),
                                KeySchemaElement.builder().attributeName("gsi1sk").keyType(KeyType.RANGE).build())
                        .projection(Projection.builder().projectionType(ProjectionType.ALL).build())
                        .build()));
    }
}
