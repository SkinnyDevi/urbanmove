package com.urbanmove.analyticsingestion.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import com.urbanmove.analyticsingestion.application.port.DataLakeWriter;
import com.urbanmove.analyticsingestion.application.port.EventSchemaValidator;
import com.urbanmove.analyticsingestion.application.port.ProcessedEventStore;
import com.urbanmove.analyticsingestion.domain.CuratedRecord;
import com.urbanmove.analyticsingestion.domain.DomainEnrichmentStrategy;
import com.urbanmove.analyticsingestion.domain.EventEnvelope;
import com.urbanmove.analyticsingestion.domain.PartitionKey;
import com.urbanmove.analyticsingestion.domain.PiiPseudonymizer;
import com.urbanmove.analyticsingestion.domain.TrustedEvent;

/** Caso de uso principal de ingesta: Raw -> Validación AsyncAPI -> Deduplicación -> Trusted -> Curated. */
public final class IngestEventUseCase {
    private static final Logger log = LoggerFactory.getLogger(IngestEventUseCase.class);
    private static final String CORRELATION_ID_MDC = "correlationId";
    private static final String SOURCE_PREFIX = "urbanmove.";
    private static final Pattern SERVICE_PATTERN = Pattern.compile("^[a-z0-9-]+$");
    private static final Pattern RECORD_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9-]+$");

    private final EventSchemaValidator validator;
    private final ProcessedEventStore processedEvents;
    private final PiiPseudonymizer pseudonymizer;
    private final DomainEnrichmentStrategy enricher;
    private final DataLakeWriter dataLakeWriter;
    private final ObjectMapper mapper;
    private final Clock clock;

    public IngestEventUseCase(
            EventSchemaValidator validator,
            ProcessedEventStore processedEvents,
            PiiPseudonymizer pseudonymizer,
            DomainEnrichmentStrategy enricher,
            DataLakeWriter dataLakeWriter,
            ObjectMapper mapper,
            Clock clock) {
        this.validator = Objects.requireNonNull(validator, "validator");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.pseudonymizer = Objects.requireNonNull(pseudonymizer, "pseudonymizer");
        this.enricher = Objects.requireNonNull(enricher, "enricher");
        this.dataLakeWriter = Objects.requireNonNull(dataLakeWriter, "dataLakeWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public IngestionResult execute(RawMessage message) {
        Objects.requireNonNull(message, "message");
        ObjectNode root;
        try {
            root = parseJsonObject(message.body());
        } catch (IllegalArgumentException e) {
            log.atError().addKeyValue("messageId", message.messageId())
                    .log("Malformed JSON message skipped: " + e.getMessage());
            return new IngestionResult(IngestionOutcome.MALFORMED_JSON, null, List.of(e.getMessage()));
        }

        String correlationId = optionalText(root, "correlationId");
        String previousCorrelationId = MDC.get(CORRELATION_ID_MDC);
        if (correlationId != null) {
            MDC.put(CORRELATION_ID_MDC, correlationId);
        } else {
            MDC.remove(CORRELATION_ID_MDC);
        }
        try {
            return processParsedMessage(message, root, correlationId);
        } finally {
            if (previousCorrelationId != null) {
                MDC.put(CORRELATION_ID_MDC, previousCorrelationId);
            } else {
                MDC.remove(CORRELATION_ID_MDC);
            }
        }
    }

    private IngestionResult processParsedMessage(RawMessage message, ObjectNode root, String correlationId) {
        Instant ingestedAt = clock.instant();
        String rawKey = buildRawKey(root, message.messageId(), ingestedAt);
        dataLakeWriter.writeJsonLine(rawKey, message.body());

        List<String> errors = validator.validate(root);
        if (!errors.isEmpty()) {
            log.atError().addKeyValue("messageId", message.messageId())
                    .addKeyValue("errors", errors)
                    .log("Contract validation failed");
            return new IngestionResult(IngestionOutcome.INVALID_CONTRACT, correlationId, errors);
        }

        EventEnvelope envelope = toEnvelope(root);
        if (!processedEvents.tryClaim(envelope.eventId(), envelope.correlationId(), ingestedAt)) {
            log.atInfo().addKeyValue("eventId", envelope.eventId().toString())
                    .addKeyValue("eventType", envelope.eventType())
                    .log("Duplicate event ignored");
            return new IngestionResult(IngestionOutcome.DUPLICATE_IGNORED, envelope.correlationId(), List.of());
        }

        try {
            writeTrustedAndCurated(envelope, ingestedAt);
            return new IngestionResult(IngestionOutcome.INGESTED, envelope.correlationId(), List.of());
        } catch (RuntimeException e) {
            releaseClaimBestEffort(envelope.eventId());
            throw e;
        }
    }

    private void writeTrustedAndCurated(EventEnvelope envelope, Instant ingestedAt) {
        PiiPseudonymizer.PseudonymizationResult pseudo = pseudonymizer.pseudonymize(envelope);
        TrustedEvent trusted = new TrustedEvent(envelope, ingestedAt, pseudo.piiPseudonymized(), pseudo.payload());
        String trustedKey = PartitionKey.trustedKey(
                envelope.eventType(), envelope.timestamp(), envelope.eventId(), ingestedAt);
        dataLakeWriter.writeJsonLine(trustedKey, toJsonLine(trusted.toJson(mapper)));

        CuratedRecord curated = enricher.enrich(trusted);
        String curatedKey = PartitionKey.curatedKey(
                curated.domain(), envelope.timestamp(), envelope.eventId(), ingestedAt);
        dataLakeWriter.writeJsonLine(curatedKey, toJsonLine(curated.toJson(mapper)));

        log.atInfo().addKeyValue("eventId", envelope.eventId().toString())
                .addKeyValue("eventType", envelope.eventType())
                .addKeyValue("domain", curated.domain().slug())
                .addKeyValue("piiPseudonymized", trusted.piiPseudonymized())
                .log("Event ingested");
    }

    private void releaseClaimBestEffort(UUID eventId) {
        try {
            processedEvents.releaseClaim(eventId);
        } catch (RuntimeException releaseFailure) {
            log.atWarn().addKeyValue("eventId", eventId.toString())
                    .log("Failed to release dedup claim after storage error: " + releaseFailure.getMessage());
        }
    }

    private ObjectNode parseJsonObject(String body) {
        try {
            JsonNode tree = mapper.readTree(body);
            if (!(tree instanceof ObjectNode objectNode)) {
                throw new IllegalArgumentException("Expected JSON object");
            }
            return objectNode;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Malformed JSON: " + e.getOriginalMessage(), e);
        }
    }

    private static String buildRawKey(ObjectNode root, String messageId, Instant ingestedAt) {
        Instant rawTimestamp = parseTimestampOrFallback(root, ingestedAt);
        String rawService = parseSourceServiceOrFallback(root);
        String rawRecordId = parseRecordIdOrFallback(root, messageId);
        return PartitionKey.rawKey(rawTimestamp, rawService, rawRecordId);
    }

    private static Instant parseTimestampOrFallback(ObjectNode root, Instant fallback) {
        String raw = optionalText(root, "timestamp");
        if (raw == null) {
            return fallback;
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }

    private static String parseSourceServiceOrFallback(ObjectNode root) {
        String source = optionalText(root, "source");
        if (source == null || !source.startsWith(SOURCE_PREFIX)) {
            return "unknown";
        }
        String suffix = source.substring(SOURCE_PREFIX.length());
        return SERVICE_PATTERN.matcher(suffix).matches() ? suffix : "unknown";
    }

    private static String parseRecordIdOrFallback(ObjectNode root, String messageId) {
        String eventId = optionalText(root, "eventId");
        if (eventId != null && RECORD_ID_PATTERN.matcher(eventId).matches()) {
            return eventId;
        }
        return messageId;
    }

    private static EventEnvelope toEnvelope(ObjectNode root) {
        return new EventEnvelope(
                UUID.fromString(root.get("eventId").asText()),
                OffsetDateTime.parse(root.get("timestamp").asText()).toInstant(),
                root.get("source").asText(),
                root.get("eventType").asText(),
                root.get("schemaVersion").asText(),
                root.get("correlationId").asText(),
                (ObjectNode) root.get("payload"));
    }

    private String toJsonLine(ObjectNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize analytical record", e);
        }
    }

    private static String optionalText(ObjectNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String text = node.asText();
        return text.isBlank() ? null : text;
    }
}
