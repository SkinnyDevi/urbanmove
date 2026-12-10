package com.urbanmove.datamartsbuilder.infrastructure.in.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.infrastructure.logging.JsonLogEncoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Adaptador de entrada Lambda para datamarts-builder: despacha eventos S3, SQS-S3, EventBridge o rebuild manual.
 */
public final class DatamartsBuilderHandler {

    private static final Logger log = LoggerFactory.getLogger(DatamartsBuilderHandler.class);
    private static final String DEFAULT_PREFIX = "trusted/";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final BuildDataMarts buildDataMarts;
    private final Duration safetyMargin;
    private final ObjectMapper json;

    public DatamartsBuilderHandler(BuildDataMarts buildDataMarts, Duration safetyMargin) {
        this(buildDataMarts, safetyMargin, new ObjectMapper().findAndRegisterModules());
    }

    public DatamartsBuilderHandler(BuildDataMarts buildDataMarts, Duration safetyMargin, ObjectMapper json) {
        this.buildDataMarts = Objects.requireNonNull(buildDataMarts, "buildDataMarts");
        this.safetyMargin = Objects.requireNonNull(safetyMargin, "safetyMargin");
        this.json = Objects.requireNonNull(json, "json");
    }

    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        String correlationId = extractCorrelationId(event);
        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        try {
            if (context != null && context.getRemainingTimeInMillis() < safetyMargin.toMillis()) {
                log.atWarn()
                        .addKeyValue("remainingMs", context.getRemainingTimeInMillis())
                        .log("Not enough execution time remaining before safety margin");
            }

            BuildDataMarts.Command command = parseCommand(event, correlationId);
            String mode = command instanceof BuildDataMarts.Command.IncrementalFromKeys
                    ? "incremental"
                    : "rebuild";

            BuildDataMarts.Result result = buildDataMarts.execute(command);

            if (result.duplicateEventsIgnored() > 0) {
                log.atInfo()
                        .addKeyValue("duplicateEventsIgnored", result.duplicateEventsIgnored())
                        .log("Duplicate event ignored");
            }

            log.atInfo()
                    .addKeyValue("mode", mode)
                    .addKeyValue("eventsRead", result.eventsRead())
                    .addKeyValue("eventsProcessed", result.eventsProcessed())
                    .addKeyValue("duplicateEventsIgnored", result.duplicateEventsIgnored())
                    .addKeyValue("martsWritten", result.martsWritten())
                    .log("Datamarts builder execution completed");

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "OK");
            response.put("mode", mode);
            response.put("correlationId", correlationId);
            response.put("eventsRead", result.eventsRead());
            response.put("eventsProcessed", result.eventsProcessed());
            response.put("duplicateEventsIgnored", result.duplicateEventsIgnored());
            response.put("martsWritten", result.martsWritten());
            return response;
        } finally {
            MDC.remove(JsonLogEncoder.CORRELATION_ID);
        }
    }

    private BuildDataMarts.Command parseCommand(Map<String, Object> event, String correlationId) {
        if (event == null || event.isEmpty()) {
            return new BuildDataMarts.Command.RebuildFromPrefix(DEFAULT_PREFIX, correlationId);
        }

        if (event.get("Records") instanceof List<?> records && !records.isEmpty()) {
            String firstSource = firstEventSource(records);
            if ("aws:s3".equals(firstSource)) {
                return new BuildDataMarts.Command.IncrementalFromKeys(
                        extractS3KeysFromRecords(records), correlationId);
            }

            if ("aws:sqs".equals(firstSource)) {
                return new BuildDataMarts.Command.IncrementalFromKeys(
                        extractS3KeysFromSqsRecords(records), correlationId);
            }
        }

        if (isScheduledEvent(event)) {
            String prefix = extractPrefix(asMap(event.get("detail")));
            return new BuildDataMarts.Command.RebuildFromPrefix(prefix, correlationId);
        }

        if (event.get("keys") instanceof List<?> rawKeys) {
            List<String> keys = new ArrayList<>();
            for (Object rawKey : rawKeys) {
                if (rawKey instanceof String text && !text.isBlank()) {
                    String trimmed = text.trim();
                    if (isAnalyticsInputKey(trimmed)) {
                        keys.add(trimmed);
                    }
                }
            }

            return new BuildDataMarts.Command.IncrementalFromKeys(keys, correlationId);
        }

        return new BuildDataMarts.Command.RebuildFromPrefix(extractPrefix(event), correlationId);
    }

    private List<String> extractS3KeysFromRecords(List<?> records) {
        List<String> keys = new ArrayList<>();
        for (Object item : records) {
            Map<String, Object> record = asMap(item);
            Map<String, Object> s3 = asMap(record.get("s3"));
            Map<String, Object> object = asMap(s3.get("object"));
            if (object.get("key") instanceof String rawKey && !rawKey.isBlank()) {
                String decoded = URLDecoder.decode(rawKey.trim(), StandardCharsets.UTF_8);
                if (isAnalyticsInputKey(decoded)) {
                    keys.add(decoded);
                }
            }
        }

        return keys;
    }

    private List<String> extractS3KeysFromSqsRecords(List<?> sqsRecords) {
        List<String> keys = new ArrayList<>();
        for (Object item : sqsRecords) {
            Map<String, Object> sqsRecord = asMap(item);
            if (!(sqsRecord.get("body") instanceof String body) || body.isBlank()) {
                continue;
            }

            Map<String, Object> payload = parseJsonMap(body);
            if (payload.get("Message") instanceof String snsMessage && !snsMessage.isBlank()) {
                payload = parseJsonMap(snsMessage);
            }

            if (payload.get("Records") instanceof List<?> innerRecords) {
                keys.addAll(extractS3KeysFromRecords(innerRecords));
            }
        }

        return keys;
    }

    private Map<String, Object> parseJsonMap(String rawJson) {
        try {
            Map<String, Object> parsed = json.readValue(rawJson, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            log.atError()
                    .addKeyValue("reason", e.getMessage())
                    .log("Failed to parse JSON body in SQS record");
            return Map.of();
        }
    }

    private static String firstEventSource(List<?> records) {
        for (Object item : records) {
            Map<String, Object> record = asMap(item);
            if (record.get("eventSource") instanceof String source && !source.isBlank()) {
                return source.trim();
            }
        }

        return "";
    }

    private static boolean isScheduledEvent(Map<String, Object> event) {
        Object source = event.get("source");
        Object detailType = event.get("detail-type");
        return "aws.events".equals(source) || "Scheduled Event".equals(detailType);
    }

    private static String extractPrefix(Map<String, Object> source) {
        if (source.get("prefix") instanceof String rawPrefix && !rawPrefix.isBlank()) {
            return rawPrefix.trim();
        }

        return DEFAULT_PREFIX;
    }

    private static boolean isAnalyticsInputKey(String key) {
        if (!key.endsWith(".jsonl")) {
            return false;
        }

        return key.startsWith("trusted/")
                || (key.startsWith("curated/domain=") && key.contains("/events/"));
    }

    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                if (k != null) {
                    copy.put(String.valueOf(k), v);
                }
            });
            return copy;
        }

        return Map.of();
    }

    private static String extractCorrelationId(Map<String, Object> event) {
        if (event != null && event.get("correlationId") instanceof String raw && !raw.isBlank()) {
            return raw.trim();
        }
		
        return UUID.randomUUID().toString();
    }
}
