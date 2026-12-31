package com.urbanmove.incidents.infrastructure.logging;

import static com.urbanmove.incidents.infrastructure.in.http.ApiScenario.json;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.ConsoleAppender;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.KeyValuePair;

/** Formato de una línea de log, con el codificador que configura `logback.xml`. */
class JsonLogEncoderTest {

    private final LoggerContext context = new LoggerContext();

    @Test
    void aLineHasExactlyTheAgreedFields() throws Exception {
        LoggingEvent event = event(Level.WARN, "Line \"one\"\nline two");
        event.setMDCPropertyMap(Map.of("correlationId", "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01"));
        event.addKeyValuePair(new KeyValuePair("incidentId", "inc-0089"));
        event.addKeyValuePair(new KeyValuePair("attempts", 3));
        event.addKeyValuePair(new KeyValuePair("waitedMs", 7L));
        event.addKeyValuePair(new KeyValuePair("ready", true));
        event.addKeyValuePair(new KeyValuePair("at", Instant.EPOCH));
        event.addKeyValuePair(new KeyValuePair("nothing", null));
        assertEquals(json("""
                {"timestamp": "2026-11-20T14:22:10.120Z", "level": "WARN", "service": "incidents-service",
                 "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01", "message": "Line \\"one\\"\\nline two",
                 "context": {"logger": "test", "incidentId": "inc-0089", "attempts": 3, "waitedMs": 7, "ready": true,
                             "at": "1970-01-01T00:00:00Z", "nothing": null}}
                """).toString(), encode(event).toString());
    }

    @Test
    void anExceptionStaysInItsLineAndACorrelationIdIsNotInvented() throws Exception {
        LoggingEvent event = event(Level.ERROR, "Failed");
        event.setMDCPropertyMap(Map.of());
        event.setThrowableProxy(new ThrowableProxy(new IllegalStateException("broken")));
        JsonNode line = encode(event);
        assertEquals(List.of("timestamp", "level", "service", "message", "context"), namesIn(line));
        String exception = line.path("context").path("exception").asText();
        assertTrue(exception.startsWith("java.lang.IllegalStateException: broken"), exception);
        assertTrue(exception.contains("JsonLogEncoderTest"), exception);
    }

    private LoggingEvent event(Level level, String message) {
        LoggingEvent event = new LoggingEvent();
        event.setLoggerContext(context);
        event.setLoggerName("test");
        event.setLevel(level);
        event.setMessage(message);
        event.setInstant(Instant.parse("2026-11-20T14:22:10.120Z"));
        return event;
    }

    /** Usa la configuración real, para comprobar también el nombre del servicio. */
    private JsonNode encode(ILoggingEvent event) throws Exception {
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure("src/main/resources/logback.xml");
        var console = (ConsoleAppender<ILoggingEvent>) context.getLogger("ROOT").getAppender("STDOUT");
        String line = new String(console.getEncoder().encode(event), StandardCharsets.UTF_8);
        assertEquals(1, line.lines().count());
        assertTrue(line.endsWith(System.lineSeparator()));
        return json(line);
    }

    private static List<String> namesIn(JsonNode line) {
        List<String> names = new ArrayList<>();
        line.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /** El correlationId del hilo dura lo que su ámbito. */
    @Nested
    class CorrelationScopes {

        @AfterEach
        void clearLogContext() {
            MDC.clear();
        }

        @Test
        void theValueIsRemovedIfThereWasNone() {
            try (CorrelationScope ignored = CorrelationScope.open(CORRELATION_ID)) {
                assertEquals(CORRELATION_ID.toString(), MDC.get("correlationId"));
            }
            assertNull(MDC.get("correlationId"));
        }

        @Test
        void nestedScopesRestoreThePreviousValueAndNothingElse() {
            MDC.put("other", "kept");
            UUID outer = UUID.randomUUID();
            try (CorrelationScope ignored = CorrelationScope.open(outer)) {
                CorrelationScope.open(CORRELATION_ID).close();
                assertEquals(outer.toString(), MDC.get("correlationId"));
            }
            assertEquals("kept", MDC.get("other"));
        }
    }
}
