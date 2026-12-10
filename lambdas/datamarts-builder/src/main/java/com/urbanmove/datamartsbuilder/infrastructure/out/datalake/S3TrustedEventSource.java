package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.datamartsbuilder.architecture.model.common.EventEnvelope;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.ports.out.StorageUnavailableException;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Adaptador S3 para lectura en streaming de eventos JSONL desde trusted/ y curated/.../events/. */
public final class S3TrustedEventSource implements TrustedEventSource {

    private static final Logger log = LoggerFactory.getLogger(S3TrustedEventSource.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final S3Client s3;
    private final String bucket;
    private final ObjectMapper json;

    public S3TrustedEventSource(S3Client s3, String bucket, ObjectMapper json) {
        this.s3 = Objects.requireNonNull(s3, "s3");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public List<TrustedEvent> readByKeys(List<String> keys) {
        Objects.requireNonNull(keys, "keys");
        List<TrustedEvent> events = new ArrayList<>();
        for (String key : keys) {
            if (key == null || key.isBlank() || !key.endsWith(".jsonl")) {
                continue;
            }

            GetObjectRequest request = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(key)
                    .build();
            try (InputStream stream = s3.getObject(request)) {
                events.addAll(parseJsonl(stream, key));
            } catch (SdkException | IOException e) {
                throw new StorageUnavailableException("S3 getObject failed for key " + key, e);
            }
        }

        return List.copyOf(events);
    }

    @Override
    public List<TrustedEvent> readByPrefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix");
        List<String> keys = new ArrayList<>();
        try {
            ListObjectsV2Request request = ListObjectsV2Request.builder()
                    .bucket(bucket)
                    .prefix(prefix)
                    .build();
            for (var page : s3.listObjectsV2Paginator(request)) {
                for (S3Object object : page.contents()) {
                    if (object.key() != null && object.key().endsWith(".jsonl")) {
                        keys.add(object.key());
                    }
                }
            }
        } catch (SdkException e) {
            throw new StorageUnavailableException("S3 listObjectsV2 failed for prefix " + prefix, e);
        }
        if (keys.isEmpty()) {
            return List.of();
        }

        keys.sort(String::compareTo);
        return readByKeys(keys);
    }

    List<TrustedEvent> parseJsonl(InputStream input, String key) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(key, "key");
        List<TrustedEvent> parsed = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                parseLine(line, key, lineNumber).ifPresent(parsed::add);
            }
        }

        return parsed;
    }

    private java.util.Optional<TrustedEvent> parseLine(String line, String key, int lineNumber) {
        try {
            JsonNode root = json.readTree(line);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("JSONL line must be a JSON object");
            }
            String eventId = requiredText(root, "eventId");
            Instant timestamp = Instant.parse(requiredText(root, "timestamp"));
            String source = requiredText(root, "source");
            String eventType = requiredText(root, "eventType");
            String schemaVersion = requiredText(root, "schemaVersion");
            String correlationId = requiredText(root, "correlationId");

            JsonNode payloadNode = root.get("payload");
            if (payloadNode == null || !payloadNode.isObject()) {
                throw new IllegalArgumentException("payload must be a JSON object");
            }
            Map<String, Object> payload = json.convertValue(payloadNode, MAP_TYPE);

            Instant ingestedAt = timestamp;
            JsonNode ingestedAtNode = root.get("ingestedAt");
            if (ingestedAtNode != null && ingestedAtNode.isTextual() && !ingestedAtNode.asText().isBlank()) {
                ingestedAt = Instant.parse(ingestedAtNode.asText().trim());
            }

            boolean piiPseudonymized = false;
            JsonNode piiNode = root.get("piiPseudonymized");
            if (piiNode != null && piiNode.isBoolean()) {
                piiPseudonymized = piiNode.asBoolean();
            }

            EventEnvelope envelope = new EventEnvelope(
                    eventId, timestamp, source, eventType, schemaVersion, correlationId);
            return java.util.Optional.of(new TrustedEvent(envelope, ingestedAt, piiPseudonymized, payload));
        } catch (Exception e) {
            log.atError()
                    .addKeyValue("key", key)
                    .addKeyValue("lineNumber", lineNumber)
                    .addKeyValue("reason", e.getMessage())
                    .log("Skipping malformed event line in datalake object");
            return java.util.Optional.empty();
        }
    }

    private static String requiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or blank field: " + field);
        }
		
        return node.asText().trim();
    }
}
