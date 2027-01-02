package com.urbanmove.identity.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.identity.infrastructure.config.AwsConfig;
import com.urbanmove.identity.infrastructure.config.IdentityApplication;
import com.urbanmove.identity.infrastructure.config.SeedConfig;
import com.urbanmove.identity.infrastructure.config.ServiceConfig;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** Base de los tests de integración y contrato: LocalStack 4.14.0 (DynamoDB, SNS, SQS) y servicio arrancado. */
public abstract class IdentityApiTestSupport {

    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final String TABLE = "urbanmove-identity";
    protected static final String REGION = "us-east-1";
    protected static final ObjectMapper JSON = new ObjectMapper();

    protected static final GenericContainer<?> LOCALSTACK =
            new GenericContainer<>("localstack/localstack:4.14.0")
                    .withEnv("SERVICES", "dynamodb,sns,sqs")
                    .withExposedPorts(4566)
                    .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1)
                            .withStartupTimeout(Duration.ofMinutes(2)));

    protected static final String ENDPOINT;
    protected static final String TOPIC_ARN;
    protected static final ServiceConfig CONFIG;
    protected static final IdentityApplication APP;

    private static final SqsClient SQS;
    private static final String QUEUE_URL;
    private static final Map<String, List<JsonNode>> EVENTS_BY_USER = new ConcurrentHashMap<>();

    static {
        LOCALSTACK.start();
        URI endpointUri = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        ENDPOINT = endpointUri.toString();

        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");

        StaticCredentialsProvider credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create("test", "test"));
        Region region = Region.of(REGION);
        try (SnsClient sns = SnsClient.builder()
                .endpointOverride(endpointUri)
                .credentialsProvider(credentials)
                .region(region)
                .build()) {
            TOPIC_ARN = sns.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();
            SQS = SqsClient.builder()
                    .endpointOverride(endpointUri)
                    .credentialsProvider(credentials)
                    .region(region)
                    .build();
            QUEUE_URL = SQS.createQueue(r -> r.queueName("test-identity-consumer-queue")).queueUrl();
            String queueArn = SQS.getQueueAttributes(r -> r.queueUrl(QUEUE_URL)
                    .attributeNames(QueueAttributeName.QUEUE_ARN))
                    .attributes()
                    .get(QueueAttributeName.QUEUE_ARN);
            sns.subscribe(r -> r.topicArn(TOPIC_ARN)
                    .protocol("sqs")
                    .endpoint(queueArn)
                    .attributes(Map.of("RawMessageDelivery", "true")));
        }

        CONFIG = configFor(TABLE, true, TOPIC_ARN, Optional.empty());
        APP = IdentityApplication.start(CONFIG);
        Runtime.getRuntime().addShutdownHook(new Thread(APP::close));
    }

    protected static ServiceConfig configFor(
            String table, boolean createTable, String topicArn, Optional<String> seedPassword) {
        return new ServiceConfig(
                "identity-service",
                0,
                new AwsConfig(REGION, Optional.of(ENDPOINT), table, createTable, topicArn),
                3600,
                TEST_JWT_SECRET,
                new SeedConfig("classpath:seed/users.json", seedPassword));
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    protected static HttpResponse<String> requestOnPort(
            int port,
            String method,
            String path,
            String authHeader,
            String idempotencyKey,
            String correlationId,
            Object body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(15))
                    .method(method, body == null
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

    protected static HttpResponse<String> delete(String path, String bearerToken) {
        return request("DELETE", path, bearerToken, null, null, null);
    }

    protected static HttpResponse<String> put(String path, String bearerToken, Object body) {
        return request("PUT", path, bearerToken, null, null, body);
    }

    protected static HttpResponse<String> registerUser(String email, String password, String fullName) {
        return request(
                "POST",
                "/auth/register",
                null,
                UUID.randomUUID().toString(),
                null,
                Map.of("email", email, "password", password, "fullName", fullName));
    }

    protected static HttpResponse<String> loginUser(String email, String password) {
        return request(
                "POST",
                "/auth/login",
                null,
                null,
                null,
                Map.of("email", email, "password", password));
    }

    protected static String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    protected static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError("La respuesta no es JSON: " + response.body(), e);
        }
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

    protected static String adminToken() {
        return token(List.of("admin"), "usr-admin-it", Instant.now().plusSeconds(300));
    }

    protected static String token(String... roles) {
        return token(List.of(roles), "usr-caller-it", Instant.now().plusSeconds(300));
    }

    protected static List<JsonNode> awaitEvents(String userId, int count) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            List<JsonNode> events = EVENTS_BY_USER.getOrDefault(userId, List.of());
            if (events.size() >= count) {
                return List.copyOf(events);
            }
            drainQueue();
        }
        throw new AssertionError("Esperaba " + count + " eventos de " + userId + " y llegaron "
                + EVENTS_BY_USER.getOrDefault(userId, List.of()).size());
    }

    protected static List<JsonNode> eventsSoFar(String userId) {
        drainQueue();
        return List.copyOf(EVENTS_BY_USER.getOrDefault(userId, List.of()));
    }

    private static synchronized void drainQueue() {
        List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(QUEUE_URL)
                .maxNumberOfMessages(10)
                .waitTimeSeconds(1))
                .messages();
        for (Message message : messages) {
            try {
                JsonNode event = JSON.readTree(message.body());
                String userId = event.path("payload").path("userId").asText();
                EVENTS_BY_USER.computeIfAbsent(userId, k -> Collections.synchronizedList(new ArrayList<>()))
                        .add(event);
            } catch (IOException e) {
                throw new AssertionError("Mensaje SQS que no es JSON: " + message.body(), e);
            }
            SQS.deleteMessage(r -> r.queueUrl(QUEUE_URL).receiptHandle(message.receiptHandle()));
        }
    }
}
