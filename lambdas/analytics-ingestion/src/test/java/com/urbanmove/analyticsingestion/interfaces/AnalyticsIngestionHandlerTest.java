package com.urbanmove.analyticsingestion.interfaces;

import static org.junit.jupiter.api.Assertions.*;

import com.amazonaws.services.lambda.runtime.ClientContext;
import com.amazonaws.services.lambda.runtime.CognitoIdentity;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.LambdaLogger;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.urbanmove.analyticsingestion.application.IngestEventUseCase;
import com.urbanmove.analyticsingestion.application.StorageUnavailableException;
import com.urbanmove.analyticsingestion.application.port.DataLakeWriter;
import com.urbanmove.analyticsingestion.application.port.ProcessedEventStore;
import com.urbanmove.analyticsingestion.domain.DefaultDomainEnricher;
import com.urbanmove.analyticsingestion.domain.Sha256UserRegisteredPseudonymizer;
import com.urbanmove.analyticsingestion.infrastructure.LambdaComponents;
import com.urbanmove.analyticsingestion.infrastructure.validation.ClasspathAsyncApiValidator;

/** El handler SQS completo en memoria: ReportBatchItemFailures, margen de tiempo y errores transitorios. */
class AnalyticsIngestionHandlerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-20T14:22:10.123Z"), ZoneOffset.UTC);

    private static AnalyticsIngestionHandler handler(DataLakeWriter lake, ProcessedEventStore dedup) {
        IngestEventUseCase useCase = new IngestEventUseCase(
                new ClasspathAsyncApiValidator(),
                dedup,
                new Sha256UserRegisteredPseudonymizer(),
                new DefaultDomainEnricher(),
                lake,
                JSON,
                FIXED_CLOCK);
        return new AnalyticsIngestionHandler(new LambdaComponents(useCase, Duration.ofSeconds(5)));
    }

    private static String example(String eventType, UUID eventId) throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (!Files.isDirectory(dir.resolve("docs/contracts/asyncapi/examples"))) {
            dir = dir.getParent();
        }
        ObjectNode event = (ObjectNode) JSON.readTree(
                dir.resolve("docs/contracts/asyncapi/examples/" + eventType + ".json").toFile());
        event.put("eventId", eventId.toString());
        return event.toString();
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

    private static List<String> failedIds(SQSBatchResponse response) {
        return response.getBatchItemFailures().stream()
                .map(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
                .toList();
    }

    @Test
    void onlyRejectedAndMalformedMessagesAreReturnedInBatchItemFailures() throws Exception {
        InMemoryLake lake = new InMemoryLake();
        InMemoryDedup dedup = new InMemoryDedup();
        UUID reservedId = UUID.randomUUID();
        String validReserved = example("VehicleReserved", reservedId);

        ObjectNode wrongSource = (ObjectNode) JSON.readTree(example("VehicleReserved", UUID.randomUUID()));
        wrongSource.put("source", "urbanmove.rides");

        SQSBatchResponse response = handler(lake, dedup).handleRequest(batch(
                validReserved,
                validReserved,
                "{not json",
                wrongSource.toString()), new FakeContext(60_000));

        assertEquals(List.of("msg-2", "msg-3"), failedIds(response));
        long trustedCount = lake.keys.stream().filter(k -> k.startsWith("trusted/")).count();
        long curatedCount = lake.keys.stream().filter(k -> k.startsWith("curated/")).count();
        assertEquals(1, trustedCount, "el duplicado msg-1 no debe duplicar trusted/");
        assertEquals(1, curatedCount, "el duplicado msg-1 no debe duplicar curated/");
    }

    @Test
    void transientStorageErrorReturnsMessageForRetry() throws Exception {
        DataLakeWriter failingLake = (key, line) -> {
            if (key.startsWith("trusted/")) {
                throw new StorageUnavailableException("S3 temporary error", null);
            }
        };
        InMemoryDedup dedup = new InMemoryDedup();

        SQSBatchResponse response = handler(failingLake, dedup).handleRequest(
                batch(example("VehicleReserved", UUID.randomUUID())),
                new FakeContext(60_000));

        assertEquals(List.of("msg-0"), failedIds(response));
        assertTrue(dedup.seen.isEmpty(), "el claim debe liberarse tras error en trusted/");
    }

    @Test
    void lowRemainingTimeReturnsRemainingBatchUnprocessed() throws Exception {
        InMemoryLake lake = new InMemoryLake();
        SQSBatchResponse response = handler(lake, new InMemoryDedup()).handleRequest(
                batch(
                        example("VehicleReserved", UUID.randomUUID()),
                        example("RideStarted", UUID.randomUUID())),
                new FakeContext(1_000));

        assertEquals(List.of("msg-0", "msg-1"), failedIds(response));
        assertTrue(lake.keys.isEmpty());
    }

    @Test
    void emptyOrNullEventReturnsNoFailures() {
        AnalyticsIngestionHandler h = handler(new InMemoryLake(), new InMemoryDedup());

        assertTrue(h.handleRequest(null, new FakeContext(60_000)).getBatchItemFailures().isEmpty());
        assertTrue(h.handleRequest(new SQSEvent(), new FakeContext(60_000)).getBatchItemFailures().isEmpty());
    }

    private static final class InMemoryDedup implements ProcessedEventStore {
        final Set<UUID> seen = new HashSet<>();

        @Override
        public boolean tryClaim(UUID eventId, String correlationId, Instant claimedAt) {
            return seen.add(eventId);
        }

        @Override
        public void releaseClaim(UUID eventId) {
            seen.remove(eventId);
        }
    }

    private static final class InMemoryLake implements DataLakeWriter {
        final List<String> keys = new ArrayList<>();
        final Map<String, String> written = new LinkedHashMap<>();

        @Override
        public void writeJsonLine(String key, String jsonLine) {
            keys.add(key);
            written.put(key, jsonLine);
        }
    }

    private record FakeContext(int remainingMillis) implements Context {
        public String getAwsRequestId() { return "req-1"; }
        public String getLogGroupName() { return "/aws/lambda/analytics-ingestion"; }
        public String getLogStreamName() { return "test"; }
        public String getFunctionName() { return "analytics-ingestion"; }
        public String getFunctionVersion() { return "$LATEST"; }
        public String getInvokedFunctionArn() { return "arn:aws:lambda:us-east-1:000000000000:function:analytics-ingestion"; }
        public CognitoIdentity getIdentity() { return null; }
        public ClientContext getClientContext() { return null; }
        public int getRemainingTimeInMillis() { return remainingMillis; }
        public int getMemoryLimitInMB() { return 256; }
        public LambdaLogger getLogger() { return null; }
    }
}
