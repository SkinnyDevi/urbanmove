package com.urbanmove.identity.infrastructure.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;

final class JsonLogEncoderTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JsonLogEncoder encoder = new JsonLogEncoder();

    @Test
    void writesOneJsonLineWithTheStandardFieldsInOrder() {
        encoder.setService("identity-service");
        LoggingEvent event = event(null, Map.of(JsonLogEncoder.CORRELATION_ID, "corr-1"));
        event.addKeyValuePair(new KeyValuePair("userId", "usr-1"));

        assertEquals(
                "{\"timestamp\":\"2026-11-15T08:55:00.120Z\",\"level\":\"INFO\",\"service\":\"identity-service\","
                        + "\"correlationId\":\"corr-1\",\"message\":\"Hello Laura\",\"logger\":\"test-logger\","
                        + "\"context\":{\"userId\":\"usr-1\"}}\n",
                encode(event));
    }

    @Test
    void omitsCorrelationContextAndErrorWhenAbsent() throws IOException {
        JsonNode line = JSON.readTree(encode(event(null, Map.of())));

        assertFalse(line.has("correlationId"));
        assertFalse(line.has("context"));
        assertFalse(line.has("error"));
    }

    @Test
    void keepsNumbersAndBooleansAndWritesTheRestAsText() throws IOException {
        LoggingEvent event = event(null, Map.of("other", "mdc"));
        event.addKeyValuePair(new KeyValuePair("int", 3));
        event.addKeyValuePair(new KeyValuePair("decimal", new BigDecimal("1.5")));
        event.addKeyValuePair(new KeyValuePair("atomic", new AtomicLong(6)));
        event.addKeyValuePair(new KeyValuePair("flag", true));
        event.addKeyValuePair(new KeyValuePair("nothing", null));
        event.addKeyValuePair(new KeyValuePair("roles", List.of("user", "admin")));

        assertEquals(
                JSON.readTree("""
                        {"other": "mdc", "int": 3, "decimal": 1.5, "atomic": 6, "flag": true,
                         "nothing": null, "roles": "[user, admin]"}
                        """),
                JSON.readTree(encode(event)).get("context"));
    }

    @Test
    void escapesTextAndKeepsTheStackTraceInASingleLine() throws IOException {
        LoggingEvent event = event(new IllegalStateException("broken \"quote\"\nsecond line"), Map.of());
        event.addKeyValuePair(new KeyValuePair("text", "ñ \"x\"\n🚲"));

        String encoded = encode(event);

        assertEquals(encoded.length() - 1, encoded.indexOf('\n'));
        JsonNode line = JSON.readTree(encoded);
        assertEquals("ñ \"x\"\n🚲", line.get("context").get("text").asText());
        assertTrue(line.get("error").asText().contains("IllegalStateException: broken \"quote\"\nsecond line"));
    }

    private String encode(LoggingEvent event) {
        return new String(encoder.encode(event), StandardCharsets.UTF_8);
    }

    private static LoggingEvent event(Throwable thrown, Map<String, String> mdc) {
        LoggingEvent event = new LoggingEvent(
                "fqcn",
                new LoggerContext().getLogger("test-logger"),
                Level.INFO,
                "Hello {}",
                thrown,
                new Object[] {"Laura"});
        event.setInstant(Instant.parse("2026-11-15T08:55:00.120Z"));
        event.setMDCPropertyMap(mdc);
        return event;
    }
}
