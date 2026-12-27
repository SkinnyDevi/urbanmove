package com.urbanmove.relocationengine.infrastructure.out.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.urbanmove.relocationengine.architecture.model.common.RelocationStrategyType;
import com.urbanmove.relocationengine.architecture.model.common.TimeSlot;
import com.urbanmove.relocationengine.architecture.model.common.VehicleType;
import com.urbanmove.relocationengine.architecture.model.common.ZoneId;
import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;
import com.urbanmove.relocationengine.architecture.model.relocation.RelocationProposal;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Contract tests validating serialized {@code DemandHotspotDetected} events against the AsyncAPI JSON Schema. */
final class DemandHotspotContractTest {

    private static final String SCHEMA_HOST = "urbanmove.local";
    private static final String BASE_IRI = "https://" + SCHEMA_HOST + "/contracts/asyncapi/schemas/messages/";
    private static final String MESSAGE_SCHEMA = "DemandHotspotDetected.message.schema.json";
    private static final TimeSlot WINDOW = TimeSlot.hourlyWindow(Instant.parse("2026-11-16T07:00:00.000Z"));

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final EventEnvelopeSerializer serializer = new EventEnvelopeSerializer(objectMapper);
    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .resourceLoaders(loaders -> loaders.resources(DemandHotspotContractTest::readResource)));

    @Test
    void scooterThresholdProposalValidatesAgainstMessageSchema() throws IOException {
        RelocationProposal proposal = new RelocationProposal(
                new ZoneId("tafira"),
                VehicleType.SCOOTER,
                WINDOW,
                2,
                14,
                RelocationStrategyType.THRESHOLD_RULE,
                new ZoneId("las-canteras"),
                5);
        DemandHotspotEvent event = DemandHotspotEvent.fromProposal(
                "afbc7efc-b0ad-4d14-9f5b-ae6dba2b3c11",
                Instant.parse("2026-11-16T08:00:00.000Z"),
                "c0ffee00-1234-4abc-9def-556677889900",
                proposal);

        String serializedJson = serializer.serialize(event);
        assertEquals(List.of(), validate(serializedJson));
    }

    @Test
    void bikePredictiveProposalValidatesAgainstMessageSchema() throws IOException {
        RelocationProposal proposal = new RelocationProposal(
                new ZoneId("triana"),
                VehicleType.BIKE,
                WINDOW,
                1,
                18,
                RelocationStrategyType.PREDICTIVE_MODEL,
                new ZoneId("las-canteras"),
                4);
        DemandHotspotEvent event = DemandHotspotEvent.fromProposal(
                "2d7b9b90-4a87-4090-9f5b-9b701e9911aa",
                Instant.parse("2026-11-16T08:05:00.000Z"),
                "aabbccdd-1234-4abc-9def-001122334455",
                proposal);

        String serializedJson = serializer.serialize(event);
        assertEquals(List.of(), validate(serializedJson));
    }

    @Test
    void rejectsInvalidEventTypeMissingSourceZoneAndZeroQuantity() throws IOException {
        String invalidEventType = """
                {
                  "eventId": "afbc7efc-b0ad-4d14-9f5b-ae6dba2b3c11",
                  "timestamp": "2026-11-16T08:00:00.000Z",
                  "source": "urbanmove.relocation-engine",
                  "eventType": "UnknownEvent",
                  "schemaVersion": "1.0.0",
                  "correlationId": "c0ffee00-1234-4abc-9def-556677889900",
                  "payload": {
                    "zoneId": "tafira",
                    "vehicleType": "SCOOTER",
                    "timeSlot": { "start": "2026-11-16T07:00:00.000Z", "end": "2026-11-16T08:00:00.000Z" },
                    "availableVehicles": 2,
                    "demandSignals": 14,
                    "strategy": "THRESHOLD_RULE",
                    "suggestedSourceZoneId": "las-canteras",
                    "suggestedQuantity": 5
                  }
                }
                """;
        String missingSourceZone = """
                {
                  "eventId": "afbc7efc-b0ad-4d14-9f5b-ae6dba2b3c11",
                  "timestamp": "2026-11-16T08:00:00.000Z",
                  "source": "urbanmove.relocation-engine",
                  "eventType": "DemandHotspotDetected",
                  "schemaVersion": "1.0.0",
                  "correlationId": "c0ffee00-1234-4abc-9def-556677889900",
                  "payload": {
                    "zoneId": "tafira",
                    "vehicleType": "SCOOTER",
                    "timeSlot": { "start": "2026-11-16T07:00:00.000Z", "end": "2026-11-16T08:00:00.000Z" },
                    "availableVehicles": 2,
                    "demandSignals": 14,
                    "strategy": "THRESHOLD_RULE",
                    "suggestedQuantity": 5
                  }
                }
                """;
        String zeroQuantity = """
                {
                  "eventId": "afbc7efc-b0ad-4d14-9f5b-ae6dba2b3c11",
                  "timestamp": "2026-11-16T08:00:00.000Z",
                  "source": "urbanmove.relocation-engine",
                  "eventType": "DemandHotspotDetected",
                  "schemaVersion": "1.0.0",
                  "correlationId": "c0ffee00-1234-4abc-9def-556677889900",
                  "payload": {
                    "zoneId": "tafira",
                    "vehicleType": "SCOOTER",
                    "timeSlot": { "start": "2026-11-16T07:00:00.000Z", "end": "2026-11-16T08:00:00.000Z" },
                    "availableVehicles": 2,
                    "demandSignals": 14,
                    "strategy": "THRESHOLD_RULE",
                    "suggestedSourceZoneId": "las-canteras",
                    "suggestedQuantity": 0
                  }
                }
                """;

        assertFalse(validate(invalidEventType).isEmpty());
        assertFalse(validate(missingSourceZone).isEmpty());
        assertFalse(validate(zeroQuantity).isEmpty());
    }

    @Test
    void snsPublisherSetsTopicArnSerializedBodyAndEventTypeAttribute() throws IOException {
        AtomicReference<PublishRequest> capturedRequest = new AtomicReference<>();
        SnsClient stubSnsClient = stubSns(capturedRequest);
        String topicArn = "arn:aws:sns:us-east-1:000000000000:urbanmove-domain-events";
        SnsHotspotEventPublisher publisher = new SnsHotspotEventPublisher(stubSnsClient, topicArn, serializer);

        RelocationProposal proposal = new RelocationProposal(
                new ZoneId("tafira"),
                VehicleType.SCOOTER,
                WINDOW,
                2,
                14,
                RelocationStrategyType.THRESHOLD_RULE,
                new ZoneId("las-canteras"),
                5);
        DemandHotspotEvent event = DemandHotspotEvent.fromProposal(
                "afbc7efc-b0ad-4d14-9f5b-ae6dba2b3c11",
                Instant.parse("2026-11-16T08:00:00.000Z"),
                "c0ffee00-1234-4abc-9def-556677889900",
                proposal);

        publisher.publish(event);

        PublishRequest request = capturedRequest.get();
        assertNotNull(request);
        assertEquals(topicArn, request.topicArn());
        assertEquals(List.of(), validate(request.message()));

        MessageAttributeValue eventTypeAttribute = request.messageAttributes().get("eventType");
        assertNotNull(eventTypeAttribute);
        assertEquals("String", eventTypeAttribute.dataType());
        assertEquals("DemandHotspotDetected", eventTypeAttribute.stringValue());
    }

    private List<String> validate(String rawJson) throws IOException {
        Schema schema = registry.getSchema(SchemaLocation.of(BASE_IRI + MESSAGE_SCHEMA));
        JsonNode rootNode = objectMapper.readTree(rawJson);
        return schema.validate(rootNode).stream()
                .map(error -> error.getInstanceLocation() + ": " + error.getMessage())
                .toList();
    }

    private static SnsClient stubSns(AtomicReference<PublishRequest> capturedRequest) {
        return (SnsClient) Proxy.newProxyInstance(
                SnsClient.class.getClassLoader(),
                new Class<?>[]{SnsClient.class},
                (proxy, method, args) -> {
                    if ("publish".equals(method.getName())) {
                        capturedRequest.set((PublishRequest) args[0]);
                        return PublishResponse.builder().messageId("msg-1").build();
                    }
                    if ("close".equals(method.getName()))
                        return null;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static String readResource(String iri) {
        try {
            URI uri = URI.create(iri);
            if (!SCHEMA_HOST.equals(uri.getHost()))
                return null;
            String resourcePath = uri.getPath();
            if (resourcePath == null || resourcePath.contains(".."))
                return null;
            try (InputStream stream = DemandHotspotContractTest.class.getResourceAsStream(resourcePath)) {
                return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IllegalArgumentException | IOException exception) {
            return null;
        }
    }
}
