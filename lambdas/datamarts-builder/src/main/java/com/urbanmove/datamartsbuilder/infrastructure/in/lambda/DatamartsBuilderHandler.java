package com.urbanmove.datamartsbuilder.infrastructure.in.lambda;

import com.amazonaws.services.lambda.runtime.Context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.infrastructure.logging.JsonLogEncoder;

/**
 * Adaptador de entrada Lambda para datamarts-builder: despacha eventos S3, EventBridge o rebuild manual.
 */
public final class DatamartsBuilderHandler {

    private static final Logger log = LoggerFactory.getLogger(DatamartsBuilderHandler.class);

    private final BuildDataMarts buildDataMarts;
    private final Duration safetyMargin;

    public DatamartsBuilderHandler(BuildDataMarts buildDataMarts, Duration safetyMargin) {
        this.buildDataMarts = Objects.requireNonNull(buildDataMarts, "buildDataMarts");
        this.safetyMargin = Objects.requireNonNull(safetyMargin, "safetyMargin");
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

            // Scaffold Fase 1 - 2.1: el despacho completo S3/EventBridge/CLI se implementa en 2.2.
            String prefix = (event != null && event.get("prefix") instanceof String rawPrefix && !rawPrefix.isBlank())
                    ? rawPrefix.trim()
                    : "trusted/";
            BuildDataMarts.Result result = buildDataMarts.execute(
                    new BuildDataMarts.Command.RebuildFromPrefix(prefix, correlationId));

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "OK");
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

    private static String extractCorrelationId(Map<String, Object> event) {
        if (event != null && event.get("correlationId") instanceof String raw && !raw.isBlank()) {
            return raw.trim();
        }
        return UUID.randomUUID().toString();
    }
}
