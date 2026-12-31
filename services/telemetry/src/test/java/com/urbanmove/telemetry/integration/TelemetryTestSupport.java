package com.urbanmove.telemetry.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.telemetry.TelemetryApplication;
import com.urbanmove.telemetry.infrastructure.ServiceConfig;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

/** Base de los tests: LocalStack con DynamoDB, SNS y SQS, las colas del bus y telemetry arrancado. */
public abstract class TelemetryTestSupport {
    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final ObjectMapper JSON = new ObjectMapper();
    private static final String REGION = "us-east-1";

    private static final GenericContainer<?> LOCALSTACK = new GenericContainer<>("localstack/localstack:4.14.0")
            .withEnv("SERVICES", "dynamodb,sns,sqs")
            .withExposedPorts(4566)
            .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1).withStartupTimeout(Duration.ofMinutes(2)));

    protected static final SnsClient SNS;
    protected static final SqsClient SQS;
    protected static final String TOPIC_ARN;
    protected static final String DLQ_URL;
    private static final String OBSERVER_URL;
    protected static final TelemetryApplication APP;
    private static final Path EXAMPLES = findExamples();
    private static final Map<String, List<JsonNode>> EVENTS_BY_VEHICLE = new ConcurrentHashMap<>();

    static {
        LOCALSTACK.start();
        URI endpoint = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
        SNS = SnsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials).region(Region.of(REGION)).build();
        SQS = SqsClient.builder().endpointOverride(endpoint).credentialsProvider(credentials).region(Region.of(REGION)).build();
        TOPIC_ARN = SNS.createTopic(r -> r.name("urbanmove-domain-events")).topicArn();

        DLQ_URL = SQS.createQueue(r -> r.queueName("telemetry-dlq")).queueUrl();
        String queueUrl = SQS.createQueue(r -> r.queueName("telemetry-queue").attributes(Map.of(
                QueueAttributeName.VISIBILITY_TIMEOUT, "1",
                QueueAttributeName.REDRIVE_POLICY,
                "{\"deadLetterTargetArn\":\"" + arn(DLQ_URL) + "\",\"maxReceiveCount\":\"3\"}"))).queueUrl();
        subscribe(queueUrl, "{\"eventType\":[\"VehiclePurchased\",\"RideFinished\",\"RelocationOrderCompleted\",\"VehicleReturnedToService\"]}");
        OBSERVER_URL = SQS.createQueue(r -> r.queueName("observer-queue")).queueUrl();
        subscribe(OBSERVER_URL, "{\"eventType\":[\"VehicleBatteryLow\"]}");

        APP = TelemetryApplication.start(new ServiceConfig("telemetry-service", 0, REGION, endpoint.toString(),
                "urbanmove-telemetry", true, TOPIC_ARN, queueUrl, 5, 1, 15, "classpath:seed/vehicles.json",
                TEST_JWT_SECRET));
        Runtime.getRuntime().addShutdownHook(new Thread(APP::close));
    }

    private static String arn(String queueUrl) {
        return SQS.getQueueAttributes(r -> r.queueUrl(queueUrl).attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes().get(QueueAttributeName.QUEUE_ARN);
    }

    private static void subscribe(String queueUrl, String filterPolicy) {
        SNS.subscribe(r -> r.topicArn(TOPIC_ARN).protocol("sqs").endpoint(arn(queueUrl))
                .attributes(Map.of("RawMessageDelivery", "true", "FilterPolicy", filterPolicy)));
    }

    private static Path findExamples() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docs/contracts/asyncapi/examples");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("docs/contracts/asyncapi/examples not found");
    }

    protected static String newVehicle() {
        return "veh-it-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static ObjectNode example(String eventType, String vehicleId) {
        try {
            ObjectNode event = (ObjectNode) JSON.readTree(EXAMPLES.resolve(eventType + ".json").toFile());
            event.put("eventId", UUID.randomUUID().toString());
            event.put("correlationId", UUID.randomUUID().toString());
            ((ObjectNode) event.get("payload")).put("vehicleId", vehicleId);
            return event;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static void publish(String body, String eventType) {
        SNS.publish(r -> r.topicArn(TOPIC_ARN).message(body).messageAttributes(Map.of("eventType",
                MessageAttributeValue.builder().dataType("String").stringValue(eventType).build())));
    }

    protected static void publish(JsonNode event) {
        publish(event.toString(), event.get("eventType").asText());
    }

    protected static String registeredVehicle(String zone) {
        String id = newVehicle();
        ObjectNode purchased = example("VehiclePurchased", id);
        ((ObjectNode) purchased.get("payload")).put("initialZoneId", zone);
        publish(purchased);
        awaitTelemetry(id, vehicle -> true);
        return id;
    }

    protected static JsonNode awaitTelemetry(String vehicleId, java.util.function.Predicate<JsonNode> condition) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            HttpResponse<String> response = get("/telemetry/vehicles/" + vehicleId, token("admin"));
            if (response.statusCode() == 200 && condition.test(json(response))) {
                return json(response);
            }
            pause(200);
        }
        throw new AssertionError(vehicleId + " no llegó al estado esperado");
    }

    protected static Map<String, Object> reading(String vehicleId, java.time.Instant at, int battery, double km) {
        return Map.of("vehicleId", vehicleId, "recordedAt", at.toString(), "batteryLevel", battery,
                "location", Map.of("lat", 28.1, "lon", -15.4), "odometerKm", km);
    }

    @SafeVarargs
    protected static HttpResponse<String> readings(Map<String, Object>... readings) {
        return post("/telemetry/readings", token("admin"), Map.of("readings", List.of(readings)));
    }

    protected static List<JsonNode> eventsSoFar(String vehicleId) {
        awaitEventsQuietly();
        return List.copyOf(EVENTS_BY_VEHICLE.getOrDefault(vehicleId, List.of()));
    }

    protected static List<JsonNode> awaitEvents(String vehicleId, int count) {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            List<JsonNode> events = EVENTS_BY_VEHICLE.getOrDefault(vehicleId, List.of());
            if (events.size() >= count) {
                return List.copyOf(events);
            }
            drainObserver();
        }
        throw new AssertionError("Esperaba " + count + " eventos de " + vehicleId);
    }

    protected static boolean awaitInDlq(String text) {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(DLQ_URL).maxNumberOfMessages(10)
                    .waitTimeSeconds(1).visibilityTimeout(0)).messages();
            if (messages.stream().anyMatch(m -> m.body().contains(text))) {
                return true;
            }
        }
        return false;
    }

    private static void awaitEventsQuietly() {
        drainObserver();
    }

    /** Descarta los `eventId` repetidos: el outbox entrega al menos una vez (ADR-005). */
    private static synchronized void drainObserver() {
        for (Message message : SQS.receiveMessage(r -> r.queueUrl(OBSERVER_URL).maxNumberOfMessages(10)
                .waitTimeSeconds(1)).messages()) {
            try {
                JsonNode event = JSON.readTree(message.body());
                List<JsonNode> events = EVENTS_BY_VEHICLE.computeIfAbsent(event.at("/payload/vehicleId").asText(),
                        k -> Collections.synchronizedList(new ArrayList<>()));
                if (events.stream().noneMatch(known -> known.get("eventId").equals(event.get("eventId")))) {
                    events.add(event);
                }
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

    protected static HttpResponse<String> request(String method, String path, String token, Object body) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + APP.port() + path))
                    .timeout(Duration.ofSeconds(10))
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            if (body != null) {
                request.header("Content-Type", "application/json");
            }
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            if ("POST".equals(method)) {
                request.header("Idempotency-Key", UUID.randomUUID().toString());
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
        return request("GET", path, token, null);
    }

    protected static HttpResponse<String> post(String path, String token, Object body) {
        return request("POST", path, token, body);
    }

    protected static JsonNode json(HttpResponse<String> response) {
        try {
            return JSON.readTree(response.body());
        } catch (IOException e) {
            throw new AssertionError("La respuesta no es JSON: " + response.body(), e);
        }
    }

    protected static String token(String role, String subject) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder().subject(subject).claim("roles", List.of(role))
                    .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static String token(String role) {
        return token(role, "usr-admin-it");
    }
}
