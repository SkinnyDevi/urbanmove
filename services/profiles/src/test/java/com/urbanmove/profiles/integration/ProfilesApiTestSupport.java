package com.urbanmove.profiles.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.profiles.infrastructure.config.ProfilesApplication;
import com.urbanmove.profiles.infrastructure.config.ServiceConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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

/** Base común de tests de integración y contrato: LocalStack (DynamoDB, SNS, SQS + DLQ), FakeZones y profiles. */
public abstract class ProfilesApiTestSupport {

    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final String TABLE = "urbanmove-profiles";
    protected static final ObjectMapper JSON = new ObjectMapper();

    protected static final GenericContainer<?> LOCALSTACK =
            new GenericContainer<>("localstack/localstack:4.14.0")
                    .withEnv("SERVICES", "dynamodb,sns,sqs")
                    .withExposedPorts(4566)
                    .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1)
                            .withStartupTimeout(Duration.ofMinutes(2)));

    private static final String REGION = "us-east-1";

    protected static final FakeZones ZONES;
    protected static final String TOPIC_ARN;
    protected static final String QUEUE_URL;
    protected static final String DLQ_URL;
    protected static final ServiceConfig CONFIG;
    protected static final ProfilesApplication APP;

    private static final SnsClient SNS;
    private static final SqsClient SQS;

    static {
        LOCALSTACK.start();
        URI endpoint = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));

        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");

        StaticCredentialsProvider credentials =
                StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
        Region region = Region.of(REGION);

        SNS = SnsClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(credentials)
                .region(region)
                .build();
        SQS = SqsClient.builder()
                .endpointOverride(endpoint)
                .credentialsProvider(credentials)
                .region(region)
                .build();

        TOPIC_ARN = SNS.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();
        DLQ_URL = SQS.createQueue(r -> r.queueName("profiles-dlq")
                        .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "1")))
                .queueUrl();
        String dlqArn = SQS.getQueueAttributes(r -> r.queueUrl(DLQ_URL)
                        .attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes()
                .get(QueueAttributeName.QUEUE_ARN);

        String redrivePolicy = "{\"deadLetterTargetArn\":\"" + dlqArn + "\",\"maxReceiveCount\":\"3\"}";
        QUEUE_URL = SQS.createQueue(r -> r.queueName("profiles-queue")
                        .attributes(Map.of(
                                QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                                QueueAttributeName.REDRIVE_POLICY, redrivePolicy)))
                .queueUrl();
        String queueArn = SQS.getQueueAttributes(r -> r.queueUrl(QUEUE_URL)
                        .attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes()
                .get(QueueAttributeName.QUEUE_ARN);

        SNS.subscribe(r -> r.topicArn(TOPIC_ARN)
                .protocol("sqs")
                .endpoint(queueArn)
                .attributes(Map.of("RawMessageDelivery", "true")));

        ZONES = new FakeZones();
        CONFIG = new ServiceConfig(
                "profiles-service",
                0,
                REGION,
                endpoint.toString(),
                TABLE,
                true,
                QUEUE_URL,
                1,
                ZONES.url().toString(),
                TEST_JWT_SECRET);
        APP = ProfilesApplication.start(CONFIG);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            APP.close();
            ZONES.close();
            SNS.close();
            SQS.close();
        }));
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @AfterEach
    void resetFakeZones() {
        ZONES.down(false);
    }

    protected static HttpResponse<String> request(
            String method, String path, String token, String correlationId, Object body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + APP.port() + path))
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
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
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

    protected static HttpResponse<String> get(String path, String token) {
        return request("GET", path, token, null, null);
    }

    protected static HttpResponse<String> patch(String path, String token, Object body) {
        return request("PATCH", path, token, null, body);
    }

    protected static HttpResponse<String> delete(String path, String token) {
        return request("DELETE", path, token, null, null);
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

    protected static String userToken(String userId) {
        return token(List.of("user"), userId, Instant.now().plusSeconds(300));
    }

    protected static String adminToken() {
        return token(List.of("admin"), "usr-admin-it", Instant.now().plusSeconds(300));
    }

    protected static String serviceAdminToken() {
        return token(List.of("admin"), "svc-test", Instant.now().plusSeconds(300));
    }

    protected static String token(List<String> roles, String subject, Instant expiresAt) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject)
                    .claim("roles", roles)
                    .issueTime(new Date())
                    .expirationTime(Date.from(expiresAt))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String userRegisteredEvent(
            UUID eventId, String userId, String email, String fullName, String role) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("userId", userId);
            payload.put("email", email);
            payload.put("fullName", fullName);
            payload.put("role", role);

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId.toString());
            envelope.put("timestamp", Instant.now().toString());
            envelope.put("source", "urbanmove.identity");
            envelope.put("eventType", "UserRegistered");
            envelope.put("schemaVersion", "1.0.0");
            envelope.put("correlationId", UUID.randomUUID().toString());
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

    protected static void sendRawToQueue(String rawBody) {
        SQS.sendMessage(r -> r.queueUrl(QUEUE_URL).messageBody(rawBody));
    }

    protected static JsonNode awaitActiveProfile(String userId) {
        String token = userToken(userId);
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = get("/profiles/me", token);
            if (response.statusCode() == 200) {
                return json(response);
            }
            sleepMillis(150);
        }
        throw new AssertionError("Profile for " + userId + " was not projected within timeout");
    }

    protected static void awaitQueueBarrier() {
        String sentinelUser = newUserId();
        publishToBus(
                "UserRegistered",
                userRegisteredEvent(
                        UUID.randomUUID(), sentinelUser, sentinelUser + "@example.com", "Sentinel User", "user"));
        awaitActiveProfile(sentinelUser);
    }

    protected static String awaitDlqMessageContaining(String marker) {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(DLQ_URL)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(1))
                    .messages();
            for (Message message : messages) {
                if (message.body() != null && message.body().contains(marker)) {
                    SQS.deleteMessage(r -> r.queueUrl(DLQ_URL).receiptHandle(message.receiptHandle()));
                    return message.body();
                }
                SQS.changeMessageVisibility(r -> r.queueUrl(DLQ_URL)
                        .receiptHandle(message.receiptHandle())
                        .visibilityTimeout(0));
            }
            sleepMillis(200);
        }
        throw new AssertionError("Expected DLQ message containing '" + marker + "' did not arrive");
    }

    protected static List<String> peekDlqMessages() {
        return SQS.receiveMessage(r -> r.queueUrl(DLQ_URL)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(1)
                        .visibilityTimeout(0))
                .messages()
                .stream()
                .map(Message::body)
                .toList();
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
