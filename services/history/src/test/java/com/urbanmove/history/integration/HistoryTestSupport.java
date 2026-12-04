package com.urbanmove.history.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

import com.urbanmove.history.HistoryApplication;
import com.urbanmove.history.infrastructure.ServiceConfig;

/** Base de los tests: LocalStack con DynamoDB, SNS y SQS y el servicio history arrancado. */
public abstract class HistoryTestSupport {
    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final ObjectMapper JSON = new ObjectMapper();
    private static final String REGION = "us-east-1";

    protected static final GenericContainer<?> LOCALSTACK = new GenericContainer<>("localstack/localstack:4.14.0")
            .withEnv("SERVICES", "dynamodb,sns,sqs")
            .withExposedPorts(4566)
            .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));

    protected static final SnsClient SNS;
    protected static final SqsClient SQS;
    protected static final String TOPIC_ARN;
    protected static final String QUEUE_URL;
    protected static final String DLQ_URL;
    protected static final HistoryApplication APP;
    private static final Path EXAMPLES = findExamples();

    private static final int LONG_POLL_SECONDS = 5;

    static {
        LOCALSTACK.start();
        URI endpoint = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));

        SNS = SnsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials).region(Region.of(REGION)).build();
        SQS = SqsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials).region(Region.of(REGION)).build();
        TOPIC_ARN = SNS.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();
        DLQ_URL = SQS.createQueue(r -> r.queueName("history-dlq")).queueUrl();
        String dlqArn = arn(DLQ_URL);

        QUEUE_URL = SQS.createQueue(r -> r.queueName("history-queue").attributes(Map.of(
                QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                QueueAttributeName.REDRIVE_POLICY,
                "{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"3\"}"))).queueUrl();
        SNS.subscribe(r -> r.topicArn(TOPIC_ARN).protocol("sqs").endpoint(arn(QUEUE_URL)).attributes(Map.of(
                "RawMessageDelivery", "true",
                "FilterPolicy", "{\"eventType\":[\"VehiclePurchased\",\"VehicleReserved\",\"ReservationCancelled\","
                        + "\"ReservationExpired\",\"RideStarted\",\"RideFinished\",\"VehicleBatteryLow\","
                        + "\"VehicleWithdrawnForMaintenance\",\"VehicleReturnedToService\","
                        + "\"RelocationOrderCreated\",\"RelocationOrderCompleted\",\"VehicleRetired\"]}")));

        APP = HistoryApplication.start(new ServiceConfig("history-service", 0, REGION, endpoint.toString(),
                "urbanmove-history", true, QUEUE_URL, LONG_POLL_SECONDS, TEST_JWT_SECRET));
        Runtime.getRuntime().addShutdownHook(new Thread(APP::close));
    }

    private static String arn(String queueUrl) {
        return SQS.getQueueAttributes(r -> r.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes().get(QueueAttributeName.QUEUE_ARN);
    }

    private static Path findExamples() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docs/contracts/asyncapi/examples");
            if (Files.isDirectory(candidate)) 
                return candidate;
        }

        throw new IllegalStateException("docs/contracts/asyncapi/examples not found");
    }

    protected static ObjectNode example(String eventType, String vehicleId, String userId,
                                        Instant timestamp, UUID correlationId) {
        try {
            ObjectNode event = (ObjectNode) JSON.readTree(EXAMPLES.resolve(eventType + ".json").toFile());
            event.put("eventId", UUID.randomUUID().toString());
            event.put("correlationId", (correlationId != null ? correlationId : UUID.randomUUID()).toString());
            event.put("timestamp", (timestamp != null ? timestamp : Instant.now()).toString());
            
			ObjectNode payload = (ObjectNode) event.get("payload");
            if (vehicleId != null && payload.has("vehicleId")) 
                payload.put("vehicleId", vehicleId);
            
            if (userId != null && payload.has("userId")) 
                payload.put("userId", userId);
            
            return event;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static ObjectNode relocationCompleted(List<String> vehicleIds, String targetZoneId, Instant timestamp) {
        ObjectNode event = example("RelocationOrderCompleted", null, null, timestamp, null);
        ObjectNode payload = (ObjectNode) event.get("payload");
        payload.put("targetZoneId", targetZoneId);
        ArrayNode ids = payload.putArray("vehicleIds");
        vehicleIds.forEach(ids::add);
        return event;
    }

    protected static void publish(JsonNode event) {
        publishRaw(event.toString(), event.get("eventType").asText());
    }

    protected static void publishRaw(String body, String eventType) {
        SNS.publish(r -> r.topicArn(TOPIC_ARN).message(body).messageAttributes(Map.of("eventType",
                MessageAttributeValue.builder().dataType("String").stringValue(eventType).build())));
    }

    protected static void sendDirectlyToQueue(String body) {
        SQS.sendMessage(r -> r.queueUrl(QUEUE_URL).messageBody(body));
    }

    protected static String newVehicle() {
        return "veh-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String newUser() {
        return "usr-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static JsonNode awaitEventInGlobalHistory(String eventId) {
        long deadline = System.currentTimeMillis() + 15_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = get("/history/events?limit=200", token("usr-admin", "admin"));
            if (response.statusCode() == 200) {
                last = json(response);
                for (JsonNode item : last.get("items")) {
                    if (eventId.equals(item.get("eventId").asText())) 
                        return item;
                }
            }

            pause(200);
        }

        throw new AssertionError("El evento " + eventId + " no apareció en /history/events. Último: " + last);
    }

    protected static JsonNode awaitVehicleEvents(String vehicleId, int minCount) {
        return awaitTimeline("/history/vehicles/" + vehicleId + "?limit=200", token("usr-staff", "maintenance"), minCount);
    }

    protected static JsonNode awaitUserEvents(String userId, int minCount) {
        return awaitTimeline("/history/users/" + userId + "?limit=200", token(userId, "user"), minCount);
    }

    private static JsonNode awaitTimeline(String path, String jwt, int minCount) {
        long deadline = System.currentTimeMillis() + 15_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = get(path, jwt);
            if (response.statusCode() == 200) {
                last = json(response);
                if (last.get("items").size() >= minCount) 
                    return last;
            }

            pause(200);
        }
        throw new AssertionError("Timeline " + path + " no alcanzó " + minCount + " eventos. Último: " + last);
    }

    protected static boolean awaitInDlq(String text) {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(DLQ_URL).maxNumberOfMessages(10)
                    .waitTimeSeconds(1).visibilityTimeout(0)).messages();
            if (messages.stream().anyMatch(m -> m.body().contains(text))) 
                return true;
        }

        return false;
    }

    protected static boolean awaitInDlqQuickly(String text) {
        return SQS.receiveMessage(r -> r.queueUrl(DLQ_URL).maxNumberOfMessages(10)
                .waitTimeSeconds(1).visibilityTimeout(0)).messages().stream().anyMatch(m -> m.body().contains(text));
    }

    protected static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    protected static HttpResponse<String> get(String path, String token) {
        return getWithCorrelation(path, token, null);
    }

    protected static HttpResponse<String> getWithCorrelation(String path, String token, String correlationId) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + APP.port() + path))
                    .timeout(Duration.ofSeconds(5)).GET();
            if (token != null) 
                request.header("Authorization", "Bearer " + token);
            
            if (correlationId != null) 
                request.header("X-Correlation-Id", correlationId);
            
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError("La respuesta no es JSON: " + response.body(), e);
        }
    }

    protected static String token(String subject, String... roles) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .claim("roles", List.of(roles))
                    .issueTime(new Date())
                    .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                    .build();
					
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
