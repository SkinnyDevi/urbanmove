package com.urbanmove.analyticsingestion.contract;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.urbanmove.analyticsingestion.application.IngestEventUseCase;
import com.urbanmove.analyticsingestion.application.IngestionOutcome;
import com.urbanmove.analyticsingestion.application.IngestionResult;
import com.urbanmove.analyticsingestion.application.RawMessage;
import com.urbanmove.analyticsingestion.application.port.DataLakeWriter;
import com.urbanmove.analyticsingestion.application.port.ProcessedEventStore;
import com.urbanmove.analyticsingestion.domain.DefaultDomainEnricher;
import com.urbanmove.analyticsingestion.domain.Sha256UserRegisteredPseudonymizer;
import com.urbanmove.analyticsingestion.infrastructure.validation.ClasspathAsyncApiValidator;

/** Valida que ClasspathAsyncApiValidator y la capa trusted cumplen los contratos de docs/. */
class AsyncApiAndTrustedContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path DOCS = findDocsDir();
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build())
                    .resourceLoaders(loaders -> loaders.resources(AsyncApiAndTrustedContractTest::readDocFile)));

    private static final Set<String> EXPECTED_EVENTS = Set.of(
            "UserRegistered", "VehiclePurchased", "VehicleReserved", "ReservationCancelled", "ReservationExpired",
            "RideStarted", "RideFinished", "VehicleBatteryLow", "VehicleWithdrawnForMaintenance",
            "VehicleReturnedToService", "DemandHotspotDetected", "RelocationOrderCreated", "RelocationOrderCompleted",
            "VehicleRetired");

    private final ClasspathAsyncApiValidator validator = new ClasspathAsyncApiValidator();

    private static Path findDocsDir() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("docs/contracts/asyncapi"))
                    && Files.isRegularFile(dir.resolve("docs/datamarts/schemas/trusted-event.schema.json"))) {
                return dir.resolve("docs").normalize();
            }
        }
        throw new IllegalStateException("docs directory not found");
    }

    private static String readDocFile(String iri) {
        try {
            Path file = Path.of(URI.create(iri)).toAbsolutePath().normalize();
            return file.startsWith(DOCS) && Files.isRegularFile(file) ? Files.readString(file) : null;
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }

    static List<String> officialEventTypes() {
        return EXPECTED_EVENTS.stream().sorted().toList();
    }

    private static ObjectNode readExample(String eventType) throws IOException {
        Path example = DOCS.resolve("contracts/asyncapi/examples/" + eventType + ".json");
        return (ObjectNode) JSON.readTree(example.toFile());
    }

    private IngestEventUseCase newUseCase(InMemoryLake lake) {
        return new IngestEventUseCase(
                validator,
                new InMemoryDedup(),
                new Sha256UserRegisteredPseudonymizer(),
                new DefaultDomainEnricher(),
                lake,
                JSON,
                Clock.fixed(Instant.parse("2026-11-20T14:22:10.123Z"), ZoneOffset.UTC));
    }

    @Test
    void classpathValidatorKnowsAll14OfficialEventTypes() {
        List<String> known = validator.knownEventTypes();
        assertEquals(14, known.size());
        assertEquals(EXPECTED_EVENTS, Set.copyOf(known));
        assertTrue(known.contains("VehicleRetired"));
    }

    @ParameterizedTest
    @MethodSource("officialEventTypes")
    void all14OfficialExamplesPassValidationAndProduceSchemaValidTrustedEvents(String eventType) throws Exception {
        ObjectNode example = readExample(eventType);
        InMemoryLake lake = new InMemoryLake();
        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-" + eventType, example.toString()));

        assertEquals(IngestionOutcome.INGESTED, result.outcome(),
                eventType + " debería validarse e ingerirse: " + result.errors());
        assertEquals(3, lake.keys.size());
        assertTrue(lake.keys.get(0).startsWith("raw/"));
        assertTrue(lake.keys.get(1).startsWith("trusted/event_type=" + eventType + "/"));
        assertTrue(lake.keys.get(2).startsWith("curated/domain="));

        Schema trustedSchema = REGISTRY.getSchema(SchemaLocation.of(
                DOCS.resolve("datamarts/schemas/trusted-event.schema.json").toUri().toString()));
        JsonNode trustedNode = JSON.readTree(lake.written.get(lake.keys.get(1)));
        var errors = trustedSchema.validate(trustedNode);
        assertTrue(errors.isEmpty(), eventType + " en trusted no cumple trusted-event.schema.json: " + errors);
    }

    @Test
    void userRegisteredTrustedPayloadMatchesPseudonymizedSchemaAndHasNoCleartextPii() throws Exception {
        ObjectNode example = readExample("UserRegistered");
        InMemoryLake lake = new InMemoryLake();

        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-user", example.toString()));
        assertEquals(IngestionOutcome.INGESTED, result.outcome());

        String trustedJson = lake.written.get(lake.keys.get(1));
        String curatedJson = lake.written.get(lake.keys.get(2));
        assertFalse(trustedJson.contains("laura@example.com"));
        assertFalse(trustedJson.contains("Laura Santana"));
        assertFalse(curatedJson.contains("laura@example.com"));
        assertFalse(curatedJson.contains("Laura Santana"));

        JsonNode trustedNode = JSON.readTree(trustedJson);
        String trustedUri = DOCS.resolve("datamarts/schemas/trusted-event.schema.json").toUri().toString();
        Schema payloadSchema = REGISTRY.getSchema(
                SchemaLocation.of(trustedUri + "#/$defs/pseudonymizedUserRegisteredPayload"));
        var errors = payloadSchema.validate(trustedNode.get("payload"));
        assertTrue(errors.isEmpty(), "Payload seudonimizado no cumple el esquema: " + errors);
    }

    @Test
    void wrongSourceForEventTypeIsRejectedAndArchivedToRaw() throws Exception {
        ObjectNode mutated = readExample("VehicleReserved");
        mutated.put("source", "urbanmove.rides");

        InMemoryLake lake = new InMemoryLake();
        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-wrong-source", mutated.toString()));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertFalse(result.errors().isEmpty());
        assertEquals(1, lake.keys.size());
        assertTrue(lake.keys.get(0).startsWith("raw/"));
    }

    @Test
    void missingRequiredEnvelopeFieldIsRejected() throws Exception {
        ObjectNode mutated = readExample("VehicleReserved");
        mutated.remove("correlationId");

        InMemoryLake lake = new InMemoryLake();
        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-missing-corr", mutated.toString()));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertFalse(result.errors().isEmpty());
        assertEquals(1, lake.keys.size());
        assertTrue(lake.keys.get(0).startsWith("raw/"));
    }

    @Test
    void additionalPayloadPropertyIsRejected() throws Exception {
        ObjectNode mutated = readExample("RideStarted");
        ((ObjectNode) mutated.get("payload")).put("unexpectedField", "boom");

        InMemoryLake lake = new InMemoryLake();
        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-extra-prop", mutated.toString()));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertFalse(result.errors().isEmpty());
        assertEquals(1, lake.keys.size());
        assertTrue(lake.keys.get(0).startsWith("raw/"));
    }

    @Test
    void unknownEventTypeIsRejected() throws Exception {
        ObjectNode mutated = readExample("VehicleReserved");
        mutated.put("eventType", "UnknownEvent");

        InMemoryLake lake = new InMemoryLake();
        IngestionResult result = newUseCase(lake).execute(new RawMessage("msg-unknown-type", mutated.toString()));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertFalse(result.errors().isEmpty());
        assertEquals(1, lake.keys.size());
        assertTrue(lake.keys.get(0).startsWith("raw/"));
    }

    private static final class InMemoryDedup implements ProcessedEventStore {
        private final Set<UUID> seen = new HashSet<>();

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
}
