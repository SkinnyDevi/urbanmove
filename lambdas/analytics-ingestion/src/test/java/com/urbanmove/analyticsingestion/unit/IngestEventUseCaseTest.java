package com.urbanmove.analyticsingestion.unit;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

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

import com.urbanmove.analyticsingestion.application.IngestEventUseCase;
import com.urbanmove.analyticsingestion.application.IngestionOutcome;
import com.urbanmove.analyticsingestion.application.IngestionResult;
import com.urbanmove.analyticsingestion.application.RawMessage;
import com.urbanmove.analyticsingestion.application.StorageUnavailableException;
import com.urbanmove.analyticsingestion.application.port.DataLakeWriter;
import com.urbanmove.analyticsingestion.application.port.EventSchemaValidator;
import com.urbanmove.analyticsingestion.application.port.ProcessedEventStore;
import com.urbanmove.analyticsingestion.domain.DefaultDomainEnricher;
import com.urbanmove.analyticsingestion.domain.Sha256UserRegisteredPseudonymizer;

/** Casos de uso de ingesta Raw -> Trusted -> Curated, idempotencia y manejo de fallos, sin red. */
class IngestEventUseCaseTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant FIXED_NOW = Instant.parse("2026-11-20T14:22:10.123Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private static final String VALID_RESERVED = """
            {
              "eventId": "2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03",
              "timestamp": "2026-11-15T09:00:00.000Z",
              "source": "urbanmove.reservations",
              "eventType": "VehicleReserved",
              "schemaVersion": "1.0.0",
              "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01",
              "payload": {
                "reservationId": "res-0123",
                "vehicleId": "veh-0042",
                "vehicleType": "SCOOTER",
                "userId": "usr-0007",
                "zoneId": "tafira",
                "expiresAt": "2026-11-15T09:15:00.000Z"
              }
            }
            """;

    private static final String VALID_USER_REGISTERED = """
            {
              "eventId": "0b1e7a52-1c0f-4f7a-9b51-0a6f1c2d3e01",
              "timestamp": "2026-11-15T08:55:00.000Z",
              "source": "urbanmove.identity",
              "eventType": "UserRegistered",
              "schemaVersion": "1.0.0",
              "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01",
              "payload": {
                "userId": "usr-0007",
                "email": "laura@example.com",
                "fullName": "Laura Santana",
                "role": "user"
              }
            }
            """;

    private final FakeProcessedEventStore dedup = new FakeProcessedEventStore();
    private final FakeDataLakeWriter lake = new FakeDataLakeWriter();

    private IngestEventUseCase useCase(EventSchemaValidator validator) {
        return new IngestEventUseCase(
                validator,
                dedup,
                new Sha256UserRegisteredPseudonymizer(),
                new DefaultDomainEnricher(),
                lake,
                JSON,
                FIXED_CLOCK);
    }

    @Test
    void validEventWritesRawTrustedAndCuratedInOrder() throws Exception {
        IngestionResult result = useCase(node -> List.of()).execute(new RawMessage("msg-1", VALID_RESERVED));

        assertEquals(IngestionOutcome.INGESTED, result.outcome());
        assertEquals("7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01", result.correlationId());
        assertTrue(result.errors().isEmpty());

        assertEquals(3, lake.writeOrder.size());
        String rawKey = lake.writeOrder.get(0);
        String trustedKey = lake.writeOrder.get(1);
        String curatedKey = lake.writeOrder.get(2);

        assertEquals(
                "raw/year=2026/month=11/day=15/source=reservations/2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                rawKey);
        assertEquals(
                "trusted/event_type=VehicleReserved/year=2026/month=11/day=15/"
                        + "20261120T142210123-2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                trustedKey);
        assertEquals(
                "curated/domain=reservations/events/year=2026/month=11/day=15/"
                        + "20261120T142210123-2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                curatedKey);

        assertEquals(VALID_RESERVED.trim(), lake.written.get(rawKey).trim());

        JsonNode trusted = JSON.readTree(lake.written.get(trustedKey));
        assertEquals("2026-11-15T09:00:00.000Z", trusted.get("timestamp").asText());
        assertEquals("2026-11-20T14:22:10.123Z", trusted.get("ingestedAt").asText());
        assertFalse(trusted.get("piiPseudonymized").asBoolean());

        JsonNode curated = JSON.readTree(lake.written.get(curatedKey));
        assertEquals("reservations", curated.get("domain").asText());
        assertEquals("tafira", curated.get("zoneId").asText());
        assertTrue(curated.get("demandSignal").asBoolean());
    }

    @Test
    void userRegisteredKeepsRawCleartextAndPseudonymizesTrustedAndCurated() throws Exception {
        IngestionResult result = useCase(node -> List.of()).execute(new RawMessage("msg-2", VALID_USER_REGISTERED));

        assertEquals(IngestionOutcome.INGESTED, result.outcome());

        String rawBody = lake.written.get(lake.writeOrder.get(0));
        String trustedBody = lake.written.get(lake.writeOrder.get(1));
        String curatedBody = lake.written.get(lake.writeOrder.get(2));

        assertTrue(rawBody.contains("laura@example.com"), "raw debe conservar el evento inmutable");
        assertTrue(rawBody.contains("Laura Santana"));

        JsonNode trusted = JSON.readTree(trustedBody);
        assertTrue(trusted.get("piiPseudonymized").asBoolean());
        assertFalse(trusted.get("payload").has("email"));
        assertFalse(trusted.get("payload").has("fullName"));
        assertTrue(trusted.get("payload").get("emailHash").asText().matches("^[a-f0-9]{64}$"));
        assertTrue(trusted.get("payload").get("fullNameHash").asText().matches("^[a-f0-9]{64}$"));

        assertTrue(lake.writeOrder.get(2).startsWith("curated/domain=users/events/"));
        assertFalse(curatedBody.contains("laura@example.com"));
        assertFalse(curatedBody.contains("Laura Santana"));
    }

    @Test
    void duplicateEventIsArchivedToRawAndIgnoredWithoutWritingTrustedOrCurated() {
        IngestEventUseCase uc = useCase(node -> List.of());

        IngestionResult first = uc.execute(new RawMessage("msg-1", VALID_RESERVED));
        assertEquals(IngestionOutcome.INGESTED, first.outcome());

        IngestionResult second = uc.execute(new RawMessage("msg-1-retry", VALID_RESERVED));
        assertEquals(IngestionOutcome.DUPLICATE_IGNORED, second.outcome());
        assertEquals("7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01", second.correlationId());

        long trustedWrites = lake.writeOrder.stream().filter(k -> k.startsWith("trusted/")).count();
        long curatedWrites = lake.writeOrder.stream().filter(k -> k.startsWith("curated/")).count();
        assertEquals(1, trustedWrites);
        assertEquals(1, curatedWrites);
    }

    @Test
    void invalidContractJsonIsStillArchivedToRawAndRejected() {
        IngestEventUseCase uc = useCase(node -> List.of("source: wrong producer"));

        IngestionResult result = uc.execute(new RawMessage("msg-invalid", VALID_RESERVED));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertEquals(List.of("source: wrong producer"), result.errors());
        assertEquals(1, lake.writeOrder.size(), "raw debe archivarse para trazabilidad");
        assertEquals(
                "raw/year=2026/month=11/day=15/source=reservations/2d3a9c74-3e2b-4b9c-9d73-2c8b3e4f5a03.jsonl",
                lake.writeOrder.get(0));
        assertTrue(dedup.claimed.isEmpty(), "un evento inválido no debe marcarse como procesado");
    }

    @Test
    void invalidJsonMissingTimestampAndSourceFallsBackToIngestedDateAndUnknownSourceInRaw() {
        IngestEventUseCase uc = useCase(node -> List.of("<root>: missing required fields"));

        IngestionResult result = uc.execute(new RawMessage("msg-99", "{\"foo\":\"bar\"}"));

        assertEquals(IngestionOutcome.INVALID_CONTRACT, result.outcome());
        assertEquals(1, lake.writeOrder.size());
        assertEquals("raw/year=2026/month=11/day=20/source=unknown/msg-99.jsonl", lake.writeOrder.get(0));
        assertEquals("{\"foo\":\"bar\"}", lake.written.get(lake.writeOrder.get(0)));
    }

    @Test
    void malformedNonJsonSkipsRawAndReturnsMalformedJson() {
        IngestEventUseCase uc = useCase(node -> List.of());

        IngestionResult result = uc.execute(new RawMessage("msg-bad", "{not json"));

        assertEquals(IngestionOutcome.MALFORMED_JSON, result.outcome());
        assertFalse(result.errors().isEmpty());
        assertTrue(lake.writeOrder.isEmpty());
        assertTrue(dedup.claimed.isEmpty());
    }

    @Test
    void transientFailureWritingTrustedReleasesDedupClaimAndPropagates() {
        lake.failOnPrefix("trusted/");
        IngestEventUseCase uc = useCase(node -> List.of());

        assertThrows(StorageUnavailableException.class, () -> uc.execute(new RawMessage("msg-1", VALID_RESERVED)));

        assertTrue(dedup.claimed.isEmpty(), "el claim debe liberarse si falla la escritura en trusted/");
        assertEquals(1, dedup.releasedCount);
        assertEquals(1, lake.writeOrder.size(), "solo raw/ se completó antes del fallo");
    }

    @Test
    void transientFailureWritingCuratedReleasesDedupClaimAndPropagates() {
        lake.failOnPrefix("curated/");
        IngestEventUseCase uc = useCase(node -> List.of());

        assertThrows(StorageUnavailableException.class, () -> uc.execute(new RawMessage("msg-1", VALID_RESERVED)));

        assertTrue(dedup.claimed.isEmpty(), "el claim debe liberarse si falla la escritura en curated/");
        assertEquals(1, dedup.releasedCount);
        assertEquals(2, lake.writeOrder.size(), "raw/ y trusted/ se completaron antes del fallo en curated/");
    }

    @Test
    void transientFailureWritingRawDoesNotClaimDedupOrWriteDownstream() {
        lake.failOnPrefix("raw/");
        IngestEventUseCase uc = useCase(node -> List.of());

        assertThrows(StorageUnavailableException.class, () -> uc.execute(new RawMessage("msg-1", VALID_RESERVED)));

        assertEquals(0, dedup.tryClaimCalls);
        assertTrue(lake.writeOrder.isEmpty());
    }

    @Test
    void transientFailureOnDedupStoreDoesNotWriteTrustedOrCurated() {
        dedup.failOnTryClaim = true;
        IngestEventUseCase uc = useCase(node -> List.of());

        assertThrows(StorageUnavailableException.class, () -> uc.execute(new RawMessage("msg-1", VALID_RESERVED)));

        assertEquals(1, lake.writeOrder.size());
        assertTrue(lake.writeOrder.get(0).startsWith("raw/"));
    }

    @Test
    void nonUtcTimestampIsNormalizedToUtcInTrustedAndCuratedWhileRawRemainsUntouched() throws Exception {
        String offsetEvent = VALID_RESERVED.replace("2026-11-15T09:00:00.000Z", "2026-11-15T00:30:00+02:00");

        IngestionResult result = useCase(node -> List.of()).execute(new RawMessage("msg-tz", offsetEvent));

        assertEquals(IngestionOutcome.INGESTED, result.outcome());

        String rawKey = lake.writeOrder.get(0);
        String trustedKey = lake.writeOrder.get(1);
        String curatedKey = lake.writeOrder.get(2);

        // 2026-11-15T00:30:00+02:00 == 2026-11-14T22:30:00.000Z en UTC
        assertTrue(rawKey.startsWith("raw/year=2026/month=11/day=14/source=reservations/"));
        assertTrue(lake.written.get(rawKey).contains("2026-11-15T00:30:00+02:00"));

        assertTrue(trustedKey.startsWith("trusted/event_type=VehicleReserved/year=2026/month=11/day=14/"));
        JsonNode trusted = JSON.readTree(lake.written.get(trustedKey));
        assertEquals("2026-11-14T22:30:00.000Z", trusted.get("timestamp").asText());

        assertTrue(curatedKey.startsWith("curated/domain=reservations/events/year=2026/month=11/day=14/"));
        JsonNode curated = JSON.readTree(lake.written.get(curatedKey));
        assertEquals("2026-11-14", curated.get("eventDate").asText());
        assertEquals("22-24", curated.get("timeSlotLabel").asText());
    }

    private static final class FakeProcessedEventStore implements ProcessedEventStore {
        final Set<UUID> claimed = new HashSet<>();
        int tryClaimCalls = 0;
        int releasedCount = 0;
        boolean failOnTryClaim = false;

        @Override
        public boolean tryClaim(UUID eventId, String correlationId, Instant claimedAt) {
            tryClaimCalls++;
            if (failOnTryClaim) {
                throw new StorageUnavailableException("DynamoDB unavailable", null);
            }
            return claimed.add(eventId);
        }

        @Override
        public void releaseClaim(UUID eventId) {
            releasedCount++;
            claimed.remove(eventId);
        }
    }

    private static final class FakeDataLakeWriter implements DataLakeWriter {
        final List<String> writeOrder = new ArrayList<>();
        final Map<String, String> written = new LinkedHashMap<>();
        private String failingPrefix;

        void failOnPrefix(String prefix) {
            this.failingPrefix = prefix;
        }

        @Override
        public void writeJsonLine(String key, String jsonLine) {
            if (failingPrefix != null && key.startsWith(failingPrefix)) {
                throw new StorageUnavailableException("S3 unavailable for " + key, null);
            }
            writeOrder.add(key);
            written.put(key, jsonLine);
        }
    }
}
