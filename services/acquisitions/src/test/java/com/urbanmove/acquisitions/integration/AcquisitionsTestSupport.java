package com.urbanmove.acquisitions.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.acquisitions.AcquisitionsApplication;
import com.urbanmove.acquisitions.infrastructure.ServiceConfig;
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
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** Base de los tests: LocalStack con DynamoDB, SNS y SQS, un zones falso y acquisitions arrancado. */
public abstract class AcquisitionsTestSupport {
    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final ObjectMapper JSON = new ObjectMapper();
    private static final String REGION = "us-east-1";

    private static final GenericContainer<?> LOCALSTACK = new GenericContainer<>("localstack/localstack:4.14.0")
            .withEnv("SERVICES", "dynamodb,sns,sqs")
            .withExposedPorts(4566)
            .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));

    protected static final FakeZones ZONES = new FakeZones();
    private static final SqsClient SQS;
    private static final String OBSERVER_URL;
    protected static final AcquisitionsApplication APP;
    private static final List<JsonNode> EVENTS = Collections.synchronizedList(new ArrayList<>());

    static {
        LOCALSTACK.start();
        URI endpoint = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
        SnsClient sns = SnsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials)
                .region(Region.of(REGION)).build();
        SQS = SqsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials)
                .region(Region.of(REGION)).build();
        String topicArn = sns.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();
        OBSERVER_URL = SQS.createQueue(r -> r.queueName("observer-queue")).queueUrl();
        String queueArn = SQS.getQueueAttributes(r -> r.queueUrl(OBSERVER_URL).attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes().get(QueueAttributeName.QUEUE_ARN);
        sns.subscribe(r -> r.topicArn(topicArn).protocol("sqs").endpoint(queueArn)
                .attributes(Map.of("RawMessageDelivery", "true", "FilterPolicy", "{\"eventType\":[\"VehiclePurchased\"]}")));

        APP = AcquisitionsApplication.start(new ServiceConfig("acquisitions-service", 0, REGION, endpoint.toString(),
                "urbanmove-acquisitions", true, topicArn, 1, ZONES.url(), TEST_JWT_SECRET));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            APP.close();
            ZONES.close();
        }));
    }

    protected static Map<String, Object> body(int quantity, String zone) {
        return Map.of("vehicleType", "SCOOTER", "model", "Segway Ninebot Max G30", "quantity", quantity,
                "purchaseDate", "2026-11-20", "unitPrice", Map.of("amount", 649.0, "currency", "EUR"),
                "initialZoneId", zone, "supplier", "Segway España");
    }

    protected static List<JsonNode> eventsFor(List<String> vehicleIds, int expected) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            drain();
            List<JsonNode> found = EVENTS.stream()
                    .filter(e -> vehicleIds.contains(e.at("/payload/vehicleId").asText())).toList();
            if (found.size() >= expected) {
                return found;
            }
        }
        throw new AssertionError("Esperaba " + expected + " VehiclePurchased");
    }

    private static synchronized void drain() {
        for (Message message : SQS.receiveMessage(r -> r.queueUrl(OBSERVER_URL).maxNumberOfMessages(10)
                .waitTimeSeconds(1)).messages()) {
            try {
                EVENTS.add(JSON.readTree(message.body()));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            SQS.deleteMessage(r -> r.queueUrl(OBSERVER_URL).receiptHandle(message.receiptHandle()));
        }
    }

    protected static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    protected static HttpResponse<String> request(String method, String path, String token, Object body, String key) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + APP.port() + path))
                    .timeout(Duration.ofSeconds(20))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            if (body != null) {
                request.header("Content-Type", "application/json");
            }
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            if (key != null) {
                request.header("Idempotency-Key", key);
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

    protected static HttpResponse<String> post(String path, String token, Object body) {
        return request("POST", path, token, body, UUID.randomUUID().toString());
    }

    protected static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError("La respuesta no es JSON: " + response.body(), e);
        }
    }

    protected static List<String> vehicleIds(JsonNode acquisition) {
        List<String> ids = new ArrayList<>();
        acquisition.get("vehicleIds").forEach(id -> ids.add(id.asText()));
        return ids;
    }

    protected static String token(String role) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder().subject("usr-admin-it").claim("roles", List.of(role))
                    .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
