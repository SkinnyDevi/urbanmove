package com.urbanmove.reservations.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.reservations.infrastructure.config.ReservationsApplication;
import com.urbanmove.reservations.infrastructure.config.ServiceConfig;
import com.urbanmove.reservations.infrastructure.out.persistence.ReservationsTable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** Base común de tests de integración y contrato: LocalStack 4.14.0 (DynamoDB, SNS, SQS + DLQ), FakeAvailability y reservations. */
public abstract class ReservationsApiTestSupport {

    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final String TABLE = "urbanmove-reservations";
    protected static final String REGION = "us-east-1";
    protected static final ObjectMapper JSON = new ObjectMapper();

    protected static final GenericContainer<?> LOCALSTACK =
            new GenericContainer<>("localstack/localstack:4.14.0")
                    .withEnv("SERVICES", "dynamodb,sns,sqs")
                    .withExposedPorts(4566)
                    .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1)
                            .withStartupTimeout(Duration.ofMinutes(2)));

    protected static final String ENDPOINT;
    protected static final FakeAvailability AVAILABILITY;
    protected static final String TOPIC_ARN;
    protected static final String QUEUE_URL;
    protected static final String DLQ_URL;
    protected static final String OBSERVER_QUEUE_URL;
    protected static final DynamoDbClient DYNAMO;
    protected static final SnsClient SNS;
    protected static final SqsClient SQS;
    protected static final ServiceConfig CONFIG;
    protected static final ReservationsApplication APP;

    private static final Map<String, List<JsonNode>> EVENTS_BY_RESERVATION = new ConcurrentHashMap<>();

    static {
        LOCALSTACK.start();
        URI endpointUri = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        ENDPOINT = endpointUri.toString();

        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");

        StaticCredentialsProvider credentials =
                StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
        Region region = Region.of(REGION);

        DYNAMO = DynamoDbClient.builder()
                .endpointOverride(endpointUri)
                .credentialsProvider(credentials)
                .region(region)
                .build();
        SNS = SnsClient.builder()
                .endpointOverride(endpointUri)
                .credentialsProvider(credentials)
                .region(region)
                .build();
        SQS = SqsClient.builder()
                .endpointOverride(endpointUri)
                .credentialsProvider(credentials)
                .region(region)
                .build();

        TOPIC_ARN = SNS.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();

        DLQ_URL = SQS.createQueue(r -> r.queueName("reservations-dlq")
                        .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "1")))
                .queueUrl();
        String dlqArn = queueArn(DLQ_URL);
        String redrivePolicy = "{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"3\"}";
        QUEUE_URL = SQS.createQueue(r -> r.queueName("reservations-queue")
                        .attributes(Map.of(
                                QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                                QueueAttributeName.REDRIVE_POLICY, redrivePolicy)))
                .queueUrl();
        SNS.subscribe(r -> r.topicArn(TOPIC_ARN)
                .protocol("sqs")
                .endpoint(queueArn(QUEUE_URL))
                .attributes(Map.of(
                        "RawMessageDelivery", "true",
                        "FilterPolicy", "{\"eventType\":[\"RideStarted\",\"RideFinished\"]}")));

        OBSERVER_QUEUE_URL = SQS.createQueue(r -> r.queueName("test-reservations-observer-queue")).queueUrl();
        SNS.subscribe(r -> r.topicArn(TOPIC_ARN)
                .protocol("sqs")
                .endpoint(queueArn(OBSERVER_QUEUE_URL))
                .attributes(Map.of(
                        "RawMessageDelivery", "true",
                        "FilterPolicy",
                        "{\"eventType\":[\"VehicleReserved\",\"ReservationCancelled\",\"ReservationExpired\"]}")));

        AVAILABILITY = new FakeAvailability();
        CONFIG = new ServiceConfig(
                "reservations-service",
                0,
                REGION,
                ENDPOINT,
                TABLE,
                true,
                TOPIC_ARN,
                QUEUE_URL,
                1,
                AVAILABILITY.url().toString(),
                15,
                ServiceConfig.DEFAULT_LIST_HISTORY_DAYS,
                TEST_JWT_SECRET);
        APP = ReservationsApplication.start(CONFIG);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            APP.close();
            AVAILABILITY.close();
            DYNAMO.close();
            SNS.close();
            SQS.close();
        }));
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @AfterEach
    void resetAvailability() {
        AVAILABILITY.down(false);
    }

    private static String queueArn(String queueUrl) {
        return SQS.getQueueAttributes(r -> r.queueUrl(queueUrl)
                        .attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes()
                .get(QueueAttributeName.QUEUE_ARN);
    }

    protected static HttpResponse<String> requestOnPort(
            int port,
            String method,
            String path,
            String authHeader,
            String idempotencyKey,
            String correlationId,
            Object body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(15))
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(
                                            body instanceof String text ? text : JSON.writeValueAsString(body)));
            if (body != null) {
                request.header("Content-Type", "application/json");
            }
            if (authHeader != null) {
                request.header("Authorization", authHeader);
            }
            if (idempotencyKey != null) {
                request.header("Idempotency-Key", idempotencyKey);
            }
            if (correlationId != null) {
                request.header("X-Correlation-Id", correlationId);
            }
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static HttpResponse<String> request(
            String method,
            String path,
            String bearerToken,
            String idempotencyKey,
            String correlationId,
            Object body) {
        String authHeader = bearerToken == null ? null : "Bearer " + bearerToken;
        return requestOnPort(APP.port(), method, path, authHeader, idempotencyKey, correlationId, body);
    }

    protected static HttpResponse<String> get(String path, String bearerToken) {
        return request("GET", path, bearerToken, null, null, null);
    }

    protected static HttpResponse<String> post(
            String path, String bearerToken, String idempotencyKey, Object body) {
        return request("POST", path, bearerToken, idempotencyKey, null, body);
    }

    protected static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError("Response is not valid JSON: " + response.body(), e);
        }
    }

    protected static String newUserId() {
        return "usr-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String newVehicleId() {
        return "veh-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String newRideId() {
        return "ride-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String userToken(String userId) {
        return token(List.of("user"), userId, Instant.now().plusSeconds(600));
    }

    protected static String maintenanceToken() {
        return token(List.of("maintenance"), "usr-mnt-it", Instant.now().plusSeconds(600));
    }

    protected static String adminToken() {
        return token(List.of("admin"), "usr-admin-it", Instant.now().plusSeconds(600));
    }

    protected static String serviceExpirationToken() {
        return token(List.of("admin"), "svc-reservation-expiration", Instant.now().plusSeconds(600));
    }

    protected static String token(List<String> roles, String subject, Instant expiresAt) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .claim("roles", roles)
                    .issueTime(new Date())
                    .expirationTime(Date.from(expiresAt))
                    .build();
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                    .type(JOSEObjectType.JWT)
                    .build();
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static Map<String, AttributeValue> readDynamoItem(String tableName, String pk) {
        return DYNAMO.getItem(r -> r.tableName(tableName)
                        .consistentRead(true)
                        .key(Map.of(ReservationsTable.PK, AttributeValue.fromS(pk))))
                .item();
    }

    protected static String rideStartedJson(
            UUID eventId,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String reservationId,
            String originZoneId,
            Instant startedAt,
            UUID correlationId) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rideId", rideId);
            payload.put("vehicleId", vehicleId);
            payload.put("vehicleType", vehicleType);
            payload.put("userId", userId);
            payload.put("reservationId", reservationId);
            payload.put("originZoneId", originZoneId);
            payload.put("startedAt", ReservationsTable.timestamp(startedAt));

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId.toString());
            envelope.put("timestamp", ReservationsTable.timestamp(startedAt));
            envelope.put("source", "urbanmove.rides");
            envelope.put("eventType", "RideStarted");
            envelope.put("schemaVersion", "1.0.0");
            envelope.put("correlationId", correlationId.toString());
            envelope.put("payload", payload);
            return JSON.writeValueAsString(envelope);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String rideFinishedJson(
            UUID eventId,
            String rideId,
            String vehicleId,
            String vehicleType,
            String userId,
            String originZoneId,
            String destinationZoneId,
            Instant startedAt,
            Instant finishedAt,
            UUID correlationId) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("rideId", rideId);
            payload.put("vehicleId", vehicleId);
            payload.put("vehicleType", vehicleType);
            payload.put("userId", userId);
            payload.put("originZoneId", originZoneId);
            payload.put("destinationZoneId", destinationZoneId);
            payload.put("startedAt", ReservationsTable.timestamp(startedAt));
            payload.put("finishedAt", ReservationsTable.timestamp(finishedAt));
            payload.put("durationSeconds", Math.max(0, finishedAt.getEpochSecond() - startedAt.getEpochSecond()));
            payload.put("preliminaryCost", Map.of("amount", 1.80, "currency", "EUR"));

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId.toString());
            envelope.put("timestamp", ReservationsTable.timestamp(finishedAt));
            envelope.put("source", "urbanmove.rides");
            envelope.put("eventType", "RideFinished");
            envelope.put("schemaVersion", "1.0.0");
            envelope.put("correlationId", correlationId.toString());
            envelope.put("payload", payload);
            return JSON.writeValueAsString(envelope);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static void publishToBus(String eventType, String rawBody) {
        SNS.publish(r -> r.topicArn(TOPIC_ARN)
                .message(rawBody)
                .messageAttributes(Map.of(
                        "eventType",
                        MessageAttributeValue.builder()
                                .dataType("String")
                                .stringValue(eventType)
                                .build())));
    }

    protected static void sendRawToQueue(String queueUrl, String rawBody) {
        SQS.sendMessage(r -> r.queueUrl(queueUrl).messageBody(rawBody));
    }

    protected static List<JsonNode> awaitPublishedEvents(String reservationId, int count) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            List<JsonNode> events = EVENTS_BY_RESERVATION.getOrDefault(reservationId, List.of());
            if (events.size() >= count) {
                return List.copyOf(events);
            }
            drainObserverQueue();
        }
        throw new AssertionError("Expected " + count + " events for " + reservationId + " but got "
                + EVENTS_BY_RESERVATION.getOrDefault(reservationId, List.of()).size());
    }

    protected static void awaitCondition(String description, java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleepMillis(150);
        }
        throw new AssertionError("Condition timed out: " + description);
    }

    protected static String awaitDlqMessageContaining(String dlqUrl, String marker) {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(dlqUrl)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(1))
                    .messages();
            for (Message message : messages) {
                if (message.body() != null && message.body().contains(marker)) {
                    SQS.deleteMessage(r -> r.queueUrl(dlqUrl).receiptHandle(message.receiptHandle()));
                    return message.body();
                }
                SQS.changeMessageVisibility(r -> r.queueUrl(dlqUrl)
                        .receiptHandle(message.receiptHandle())
                        .visibilityTimeout(0));
            }
            sleepMillis(150);
        }
        throw new AssertionError("Expected DLQ message containing '" + marker + "' did not arrive");
    }

    private static synchronized void drainObserverQueue() {
        List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(1))
                .messages();
        for (Message message : messages) {
            try {
                JsonNode event = JSON.readTree(message.body());
                String resId = event.path("payload").path("reservationId").asText();
                EVENTS_BY_RESERVATION
                        .computeIfAbsent(resId, k -> Collections.synchronizedList(new ArrayList<>()))
                        .add(event);
            } catch (IOException e) {
                throw new AssertionError("Non-JSON SQS message: " + message.body(), e);
            }
            SQS.deleteMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL).receiptHandle(message.receiptHandle()));
        }
    }

    protected static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
