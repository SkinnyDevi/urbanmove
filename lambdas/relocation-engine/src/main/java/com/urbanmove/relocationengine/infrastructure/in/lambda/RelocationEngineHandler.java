package com.urbanmove.relocationengine.infrastructure.in.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.urbanmove.relocationengine.architecture.model.demand.DemandSlot;
import com.urbanmove.relocationengine.architecture.model.relocation.EvaluationSummary;
import com.urbanmove.relocationengine.architecture.ports.in.evaluation.EvaluateDemandHotspots;
import com.urbanmove.relocationengine.infrastructure.logging.JsonLogEncoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Pure primary Lambda adapter parsing invocation payloads and logging structured execution results. */
public final class RelocationEngineHandler {

    private static final Logger log = LoggerFactory.getLogger(RelocationEngineHandler.class);
    private static final DateTimeFormatter UTC_ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final EvaluateDemandHotspots evaluateDemandHotspots;

    public RelocationEngineHandler(EvaluateDemandHotspots evaluateDemandHotspots) {
        this.evaluateDemandHotspots = Objects.requireNonNull(evaluateDemandHotspots, "evaluateDemandHotspots");
    }

    /** Handles scheduled EventBridge and manual JSON invocations of the relocation engine. */
    public Map<String, Object> handleRequest(Map<String, Object> event, Context context) {
        Map<String, Object> safeEvent = event == null ? Map.of() : event;
        Map<String, Object> detail = extractDetail(safeEvent);
        String correlationId = extractCorrelationId(safeEvent, detail, context);

        MDC.put(JsonLogEncoder.CORRELATION_ID, correlationId);
        try {
            Instant requestedHourStart = extractHourStart(safeEvent, detail);
            boolean forceRepublish = extractForceRepublish(safeEvent, detail);
            EvaluateDemandHotspots.Command command =
                    new EvaluateDemandHotspots.Command(requestedHourStart, forceRepublish, correlationId);

            EvaluateDemandHotspots.Result result = evaluateDemandHotspots.execute(command);
            logSkippedHotspots(result, correlationId);
            logSummary(result.summary(), forceRepublish);
            return buildResponse(result.summary(), correlationId);
        } finally {
            MDC.remove(JsonLogEncoder.CORRELATION_ID);
        }
    }

    private static void logSkippedHotspots(EvaluateDemandHotspots.Result result, String correlationId) {
        for (DemandSlot skippedSlot : result.skippedWithoutSurplus())
            log.atWarn()
                    .addKeyValue("correlationId", correlationId)
                    .addKeyValue("zoneId", skippedSlot.zoneId().value())
                    .addKeyValue("vehicleType", skippedSlot.vehicleType().name())
                    .addKeyValue("availableAtEnd", skippedSlot.availableAtEnd())
                    .addKeyValue("demandSignals", skippedSlot.demandSignals())
                    .log("Hotspot skipped because no eligible surplus source zone exists");
    }

    private static void logSummary(EvaluationSummary summary, boolean forceRepublish) {
        log.atInfo()
                .addKeyValue("strategy", summary.strategy().name())
                .addKeyValue("forceRepublish", forceRepublish)
                .addKeyValue("slotsEvaluated", summary.slotsEvaluated())
                .addKeyValue("hotspotsDetected", summary.hotspotsDetected())
                .addKeyValue("proposalsPublished", summary.proposalsPublished())
                .addKeyValue("duplicatesSkipped", summary.duplicatesSkipped())
                .addKeyValue("skippedWithoutSurplus", summary.skippedWithoutSurplus())
                .log("Relocation engine evaluation completed");
    }

    private static Map<String, Object> buildResponse(EvaluationSummary summary, String correlationId) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", "OK");
        response.put("correlationId", correlationId);
        response.put(
                "evaluatedWindowStart",
                summary.evaluatedWindow() == null ? null : UTC_ISO_MILLIS.format(summary.evaluatedWindow().start()));
        response.put(
                "evaluatedWindowEnd",
                summary.evaluatedWindow() == null ? null : UTC_ISO_MILLIS.format(summary.evaluatedWindow().end()));
        response.put("strategy", summary.strategy().name());
        response.put("slotsEvaluated", summary.slotsEvaluated());
        response.put("hotspotsDetected", summary.hotspotsDetected());
        response.put("proposalsPublished", summary.proposalsPublished());
        response.put("duplicatesSkipped", summary.duplicatesSkipped());
        response.put("skippedWithoutSurplus", summary.skippedWithoutSurplus());
        return response;
    }

    private static Map<String, Object> extractDetail(Map<String, Object> event) {
        Object detailValue = event.get("detail");
        if (!(detailValue instanceof Map<?, ?> rawDetail))
            return Map.of();
        Map<String, Object> copy = new LinkedHashMap<>();
        rawDetail.forEach((key, value) -> {
            if (key != null)
                copy.put(String.valueOf(key), value);
        });
        return copy;
    }

    private static String extractCorrelationId(
            Map<String, Object> event,
            Map<String, Object> detail,
            Context context) {
        String eventCorrelation = optionalString(event, "correlationId");
        if (eventCorrelation != null)
            return eventCorrelation;
        String detailCorrelation = optionalString(detail, "correlationId");
        if (detailCorrelation != null)
            return detailCorrelation;
        if (context != null && context.getAwsRequestId() != null && !context.getAwsRequestId().isBlank())
            return context.getAwsRequestId().trim();
        return UUID.randomUUID().toString();
    }

    private static Instant extractHourStart(Map<String, Object> event, Map<String, Object> detail) {
        String rawHour = optionalString(event, "hourStart");
        if (rawHour == null)
            rawHour = optionalString(detail, "hourStart");
        if (rawHour == null)
            return null;
        return Instant.parse(rawHour);
    }

    private static boolean extractForceRepublish(Map<String, Object> event, Map<String, Object> detail) {
        Object value = event.containsKey("forceRepublish")
                ? event.get("forceRepublish")
                : detail.get("forceRepublish");
        if (value instanceof Boolean booleanValue)
            return booleanValue;
        if (value instanceof String stringValue)
            return Boolean.parseBoolean(stringValue.trim());
        return false;
    }

    private static String optionalString(Map<String, Object> source, String fieldName) {
        Object rawValue = source.get(fieldName);
        if (rawValue instanceof String stringValue && !stringValue.isBlank())
            return stringValue.trim();
        return null;
    }
}
