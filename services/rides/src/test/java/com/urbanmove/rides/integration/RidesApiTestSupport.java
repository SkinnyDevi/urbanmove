package com.urbanmove.rides.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.urbanmove.rides.infrastructure.config.RidesApplication;
import com.urbanmove.rides.infrastructure.config.RuntimeComponents;
import com.urbanmove.rides.infrastructure.config.ServiceConfig;
import com.urbanmove.rides.infrastructure.out.persistence.RidesTable;
import com.urbanmove.rides.unit.MutableClock;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** Base común de tests de integración y contrato: LocalStack 4.14.0 (DynamoDB, SNS, SQS) + FakeDependencies + rides. */
public abstract class RidesApiTestSupport {

    protected static final String TEST_JWT_SECRET = "test-only-secret-with-at-least-32-bytes!!";
    protected static final String TABLE = RidesTable.TABLE_NAME;
    protected static final String REGION = "us-east-1";
    protected static final ObjectMapper JSON = new ObjectMapper();
    protected static final HttpClient HTTP = HttpClient.newHttpClient();
    protected static final Instant BASE_TIME = Instant.parse("2026-11-15T09:05:00.000Z");

    // Un solo contenedor para toda la JVM de pruebas: lo elimina Ryuk al terminar.
    @SuppressWarnings("resource")
    protected static final GenericContainer<?> LOCALSTACK =
            new GenericContainer<>("localstack/localstack:4.14.0")
                    .withEnv("SERVICES", "dynamodb,sns,sqs")
                    .withExposedPorts(4566)
                    .waitingFor(Wait.forLogMessage(".*Ready\\.\\n", 1)
                            .withStartupTimeout(Duration.ofMinutes(2)));

    protected static final FakeDependencies DEPS;
    protected static final DynamoDbClient DYNAMO;
    protected static final SnsClient SNS;
    protected static final SqsClient SQS;
    protected static final String TOPIC_ARN;
    protected static final String OBSERVER_QUEUE_URL;
    protected static final MutableClock CLOCK;
    protected static final RuntimeComponents APP;
    protected static final String BASE_URL;

    private static final Map<String, List<JsonNode>> EVENTS_BY_RIDE = new ConcurrentHashMap<>();

    static {
        LOCALSTACK.start();
        URI endpointUri = URI.create("http://" + LOCALSTACK.getHost() + ":" + LOCALSTACK.getMappedPort(4566));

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
        OBSERVER_QUEUE_URL = SQS.createQueue(r -> r.queueName("rides-test-observer")).queueUrl();
        String queueArn = SQS.getQueueAttributes(r -> r.queueUrl(OBSERVER_QUEUE_URL)
                        .attributeNames(QueueAttributeName.QUEUE_ARN))
                .attributes()
                .get(QueueAttributeName.QUEUE_ARN);
        SNS.subscribe(r -> r.topicArn(TOPIC_ARN)
                .protocol("sqs")
                .endpoint(queueArn)
                .attributes(Map.of("RawMessageDelivery", "true")));

        DEPS = new FakeDependencies();
        CLOCK = new MutableClock(BASE_TIME);

        String depsUrl = DEPS.baseUri().toString();
        ServiceConfig config = new ServiceConfig(
                ServiceConfig.DEFAULT_SERVICE_NAME,
                0,
                REGION,
                endpointUri.toString(),
                TABLE,
                true,
                TOPIC_ARN,
                depsUrl,
                depsUrl,
                depsUrl,
                TEST_JWT_SECRET);

        APP = RidesApplication.start(config, CLOCK, UUID::randomUUID);
        BASE_URL = "http://127.0.0.1:" + APP.port();
    }

    @BeforeEach
    void resetEnvironment() {
        DEPS.reset();
        CLOCK.set(BASE_TIME);
        clearDynamoTable();
        EVENTS_BY_RIDE.clear();
        drainObserverQueue();
    }

    protected static HttpResponse<String> get(String path, String jwt)
            throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(BASE_URL + path))
                .header("X-Correlation-Id", UUID.randomUUID().toString())
                .GET();
        if (jwt != null) {
            req.header("Authorization", "Bearer " + jwt);
        }
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected static HttpResponse<String> post(String path, String jwt, String idempotencyKey, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(BASE_URL + path))
                .header("Content-Type", "application/json")
                .header("X-Correlation-Id", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (jwt != null) {
            req.header("Authorization", "Bearer " + jwt);
        }
        if (idempotencyKey != null) {
            req.header("Idempotency-Key", idempotencyKey);
        }
        return HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected static String jwt(String sub, String... roles) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(sub)
                    .claim("roles", List.of(roles))
                    .issueTime(Date.from(Instant.now().minusSeconds(5)))
                    .expirationTime(Date.from(Instant.now().plusSeconds(3600)))
                    .build();
            SignedJWT signed = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(), claims);
            signed.sign(new MACSigner(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)));
            return signed.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static JsonNode awaitEvent(String rideId, String eventType) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            pollObserverQueue();
            List<JsonNode> list = EVENTS_BY_RIDE.getOrDefault(rideId, List.of());
            for (JsonNode event : list) {
                if (eventType.equals(event.path("eventType").asText())) {
                    return event;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for " + eventType + " for " + rideId);
    }

    private static void pollObserverQueue() throws IOException {
        List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL)
                        .maxNumberOfMessages(10)
                        .waitTimeSeconds(0))
                .messages();
        for (Message msg : messages) {
            JsonNode node = JSON.readTree(msg.body());
            String rideId = node.path("payload").path("rideId").asText("");
            EVENTS_BY_RIDE.computeIfAbsent(rideId, _ -> new ArrayList<>()).add(node);
            SQS.deleteMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL).receiptHandle(msg.receiptHandle()));
        }
    }

    private static void drainObserverQueue() {
        while (true) {
            List<Message> messages = SQS.receiveMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL)
                            .maxNumberOfMessages(10)
                            .waitTimeSeconds(0))
                    .messages();
            if (messages.isEmpty()) {
                return;
            }
            for (Message msg : messages) {
                SQS.deleteMessage(r -> r.queueUrl(OBSERVER_QUEUE_URL).receiptHandle(msg.receiptHandle()));
            }
        }
    }

    private static void clearDynamoTable() {
        Map<String, AttributeValue> startKey = null;
        do {
            Map<String, AttributeValue> from = startKey;
            var scan = DYNAMO.scan(r -> r.tableName(TABLE).exclusiveStartKey(from));
            for (Map<String, AttributeValue> item : scan.items()) {
                DYNAMO.deleteItem(r -> r.tableName(TABLE).key(Map.of(RidesTable.PK, item.get(RidesTable.PK))));
            }
            startKey = scan.hasLastEvaluatedKey() && !scan.lastEvaluatedKey().isEmpty()
                    ? scan.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
    }
}
