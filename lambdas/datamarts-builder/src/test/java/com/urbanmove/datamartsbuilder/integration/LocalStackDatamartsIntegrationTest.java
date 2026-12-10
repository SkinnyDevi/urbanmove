package com.urbanmove.datamartsbuilder.integration;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmove.datamartsbuilder.infrastructure.config.LambdaComponents;
import com.urbanmove.datamartsbuilder.infrastructure.config.LambdaConfig;
import com.urbanmove.datamartsbuilder.infrastructure.in.lambda.DatamartsBuilderHandler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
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
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integración E2E contra LocalStack (S3 + DynamoDB) verificando paridad 100% fila a fila
 * de dm_demand frente a ground_truth_zone_hours.csv y summary.json de synthetic-generator.
 */
final class LocalStackDatamartsIntegrationTest {

    private static final String BUCKET = "urbanmove-datalake";
    private static final String TABLE = "urbanmove-analytics";
    private static final String REGION = "us-east-1";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private static GenericContainer<?> localstack;
    private static S3Client s3;
    private static DynamoDbClient dynamo;
    private static LambdaComponents components;
    private static DatamartsBuilderHandler handler;

    private record ZoneHourKey(Instant hourStart, String zoneId) {
    }

    private record GroundTruthRow(int availableAtEnd, int demandSignals, boolean hotspot) {
    }

    @BeforeAll
    static void startLocalStack() {
        Assumptions.assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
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
        createAnalyticsTable(dynamo, TABLE);

        LambdaConfig config = new LambdaConfig(
                BUCKET,
                TABLE,
                REGION,
                Optional.of(endpoint),
                30,
                Duration.ofSeconds(2),
                Duration.ofSeconds(3),
                Duration.ofSeconds(5));
        components = LambdaComponents.create(config);
        handler = components.handler();
    }

    @AfterAll
    static void stopLocalStack() {
        if (components != null) {
            components.close();
        }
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
    void rebuildsAllSevenMartsAndMatchesSyntheticGroundTruthRowByRow(@TempDir Path tempDir) throws Exception {
        Path generatorJar = findSyntheticGeneratorJar();
        Assumptions.assumeTrue(
                generatorJar != null && Files.isRegularFile(generatorJar),
                "synthetic-generator.jar no encontrado; empaquetar tools/synthetic-generator primero");

        Path synthOut = tempDir.resolve("synth-out");
        runSyntheticGenerator(generatorJar, synthOut);

        int uploadedEvents = uploadTrustedEvents(synthOut.resolve("events.jsonl"));
        assertTrue(uploadedEvents > 0);

        Map<String, Object> response = handler.handleRequest(
                Map.of("mode", "rebuild", "prefix", "trusted/"),
                new FakeContext());

        assertEquals("OK", response.get("status"));
        assertEquals("rebuild", response.get("mode"));
        assertEquals(uploadedEvents, ((Number) response.get("eventsProcessed")).intValue());
        assertTrue(((Number) response.get("martsWritten")).intValue() > 0);

        Map<ZoneHourKey, GroundTruthRow> expected = readGroundTruthCsv(synthOut.resolve("ground_truth_zone_hours.csv"));
        Instant maxGroundTruthHour = expected.keySet().stream()
                .map(ZoneHourKey::hourStart)
                .max(Instant::compareTo)
                .orElseThrow();
        JsonNode summaryJson = JSON.readTree(synthOut.resolve("summary.json").toFile());
        int expectedHotspots = summaryJson.get("hotspotCandidates").size();

        // 1. Paridad 100% en S3 curated/domain=demand/latest_zone_hour.json
        String curatedDemandRaw = s3.getObjectAsBytes(r -> r
                        .bucket(BUCKET)
                        .key("curated/domain=demand/latest_zone_hour.json"))
                .asUtf8String();
        JsonNode curatedDemand = JSON.readTree(curatedDemandRaw);
        JsonNode curatedItems = curatedDemand.get("items");

        Map<ZoneHourKey, GroundTruthRow> s3Rows = new LinkedHashMap<>();
        for (JsonNode item : curatedItems) {
            ZoneHourKey key = new ZoneHourKey(
                    Instant.parse(item.get("timeSlot").get("start").asText()),
                    item.get("zoneId").asText());
            s3Rows.put(key, new GroundTruthRow(
                    item.get("availableAtEnd").asInt(),
                    item.get("demandSignals").asInt(),
                    item.get("hotspot").asBoolean()));
        }
        assertTrue(s3Rows.size() >= expected.size(), "S3 curated row count smaller than ground truth");

        for (Map.Entry<ZoneHourKey, GroundTruthRow> entry : expected.entrySet()) {
            GroundTruthRow actual = s3Rows.get(entry.getKey());
            assertNotNull(actual, "Missing S3 demand key from ground truth: " + entry.getKey());
            assertEquals(entry.getValue(), actual, "S3 ground truth mismatch at " + entry.getKey());
        }

        int s3Hotspots = 0;
        for (Map.Entry<ZoneHourKey, GroundTruthRow> entry : s3Rows.entrySet()) {
            if (!expected.containsKey(entry.getKey())) {
                assertTrue(
                        entry.getKey().hourStart().isAfter(maxGroundTruthHour),
                        "Unexpected extra S3 row inside ground truth window: " + entry.getKey());
                assertEquals(0, entry.getValue().demandSignals(), "Post-window tail row had signals: " + entry.getKey());
                assertEquals(false, entry.getValue().hotspot(), "Post-window tail row had hotspot: " + entry.getKey());
            }
            if (entry.getValue().hotspot()) {
                s3Hotspots++;
            }
        }
        assertEquals(expectedHotspots, s3Hotspots, "S3 hotspot count mismatch vs summary.json");

        // 2. Paridad 100% en DynamoDB DM_DEMAND#HOUR#* / ZONE#*#ALL frente a S3 y ground truth
        Map<ZoneHourKey, GroundTruthRow> dynamoRows = scanZoneHourDemandFromDynamo();
        assertEquals(s3Rows.size(), dynamoRows.size(), "DynamoDB row count mismatch vs S3 curated");
        assertEquals(s3Rows, dynamoRows, "DynamoDB demand rows differ from S3 curated");

        // 3. Verificar que los Data Marts generados por synthetic-generator están escritos en S3
        // (synthetic-generator no emite RelocationOrder*, por lo que operations queda vacío)
        for (String domain : List.of(
                "demand", "fleet", "maintenance", "rides", "reservations", "users")) {
            s3.headObject(HeadObjectRequest.builder()
                    .bucket(BUCKET)
                    .key("curated/domain=" + domain + "/latest.json")
                    .build());
        }
    }

    private static void runSyntheticGenerator(Path jar, Path outDir) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(
                "java", "-jar", jar.toString(),
                "--seed", "42",
                "--days", "7",
                "--no-validate",
                "--out", outDir.toString());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        assertTrue(finished, "synthetic-generator timed out:\n" + output);
        assertEquals(0, process.exitValue(), "synthetic-generator failed:\n" + output);
    }

    private static int uploadTrustedEvents(Path rawEventsFile) throws IOException {
        Map<String, StringBuilder> byPartition = new LinkedHashMap<>();
        int count = 0;
        for (String line : Files.readAllLines(rawEventsFile, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            ObjectNode raw = (ObjectNode) JSON.readTree(line);
            String eventType = raw.get("eventType").asText();
            String timestamp = raw.get("timestamp").asText();
            String date = timestamp.substring(0, 10);

            ObjectNode trusted = JSON.createObjectNode();
            trusted.put("eventId", raw.get("eventId").asText());
            trusted.put("timestamp", timestamp);
            trusted.put("source", raw.get("source").asText());
            trusted.put("eventType", eventType);
            trusted.put("schemaVersion", raw.get("schemaVersion").asText());
            trusted.put("correlationId", raw.get("correlationId").asText());
            trusted.put("ingestedAt", timestamp);

            ObjectNode payload = (ObjectNode) raw.get("payload").deepCopy();
            if ("UserRegistered".equals(eventType)) {
                String email = payload.remove("email").asText();
                String fullName = payload.remove("fullName").asText();
                payload.put("emailHash", sha256Hex(email.trim().toLowerCase(Locale.ROOT)));
                payload.put("fullNameHash", sha256Hex(fullName.trim()));
                trusted.put("piiPseudonymized", true);
            } else {
                trusted.put("piiPseudonymized", false);
            }
            trusted.set("payload", payload);

            String key = String.format(
                    "trusted/event_type=%s/year=%s/month=%s/day=%s/events.jsonl",
                    eventType,
                    date.substring(0, 4),
                    date.substring(5, 7),
                    date.substring(8, 10));
            byPartition.computeIfAbsent(key, ignored -> new StringBuilder())
                    .append(JSON.writeValueAsString(trusted))
                    .append('\n');
            count++;
        }

        for (Map.Entry<String, StringBuilder> entry : byPartition.entrySet()) {
            s3.putObject(
                    r -> r.bucket(BUCKET).key(entry.getKey()).contentType("application/x-ndjson"),
                    RequestBody.fromString(entry.getValue().toString(), StandardCharsets.UTF_8));
        }
        return count;
    }

    private static Map<ZoneHourKey, GroundTruthRow> readGroundTruthCsv(Path csvFile) throws IOException {
        Map<ZoneHourKey, GroundTruthRow> rows = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(csvFile, StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split(",");
            ZoneHourKey key = new ZoneHourKey(Instant.parse(cols[0]), cols[1]);
            rows.put(key, new GroundTruthRow(
                    Integer.parseInt(cols[2]),
                    Integer.parseInt(cols[3]),
                    Boolean.parseBoolean(cols[5])));
        }
        return rows;
    }

    private static Map<ZoneHourKey, GroundTruthRow> scanZoneHourDemandFromDynamo() {
        Map<ZoneHourKey, GroundTruthRow> rows = new HashMap<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanRequest.Builder request = ScanRequest.builder()
                    .tableName(TABLE)
                    .filterExpression("begins_with(#pk, :prefix) AND #grain = :grain")
                    .expressionAttributeNames(Map.of("#pk", "pk", "#grain", "grain"))
                    .expressionAttributeValues(Map.of(
                            ":prefix", AttributeValue.fromS("DM_DEMAND#HOUR#"),
                            ":grain", AttributeValue.fromS("ZONE_HOUR")));
            if (startKey != null) {
                request.exclusiveStartKey(startKey);
            }
            ScanResponse response = dynamo.scan(request.build());
            for (Map<String, AttributeValue> item : response.items()) {
                ZoneHourKey key = new ZoneHourKey(
                        Instant.parse(item.get("timeSlotStart").s()),
                        item.get("zoneId").s());
                rows.put(key, new GroundTruthRow(
                        Integer.parseInt(item.get("availableAtEnd").n()),
                        Integer.parseInt(item.get("demandSignals").n()),
                        item.get("hotspot").bool()));
            }
            startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
                    ? response.lastEvaluatedKey()
                    : null;
        } while (startKey != null);
        return rows;
    }

    private static void createAnalyticsTable(DynamoDbClient dynamoDb, String tableName) {
        dynamoDb.createTable(r -> r
                .tableName(tableName)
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
        dynamoDb.waiter().waitUntilTableExists(r -> r.tableName(tableName));
    }

    private static Path findSyntheticGeneratorJar() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("tools/synthetic-generator/target/synthetic-generator.jar");
            if (Files.isRegularFile(candidate)) {
                return candidate.normalize();
            }
        }
        return null;
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class FakeContext implements Context {
        @Override public String getAwsRequestId() { return "req-it-1"; }
        @Override public String getLogGroupName() { return "local"; }
        @Override public String getLogStreamName() { return "local"; }
        @Override public String getFunctionName() { return "datamarts-builder"; }
        @Override public String getFunctionVersion() { return "$LATEST"; }
        @Override public String getInvokedFunctionArn() { return "arn:aws:lambda:us-east-1:000000000000:function:datamarts-builder"; }
        @Override public CognitoIdentity getIdentity() { return null; }
        @Override public ClientContext getClientContext() { return null; }
        @Override public int getRemainingTimeInMillis() { return 60_000; }
        @Override public int getMemoryLimitInMB() { return 256; }
        @Override public LambdaLogger getLogger() {
            return new LambdaLogger() {
                @Override public void log(String message) {}
                @Override public void log(byte[] message) {}
            };
        }
    }
}
