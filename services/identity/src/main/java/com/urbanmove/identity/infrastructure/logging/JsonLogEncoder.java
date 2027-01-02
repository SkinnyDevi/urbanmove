package com.urbanmove.identity.infrastructure.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.event.KeyValuePair;

/** Codificador de logs JSON estructurados con timestamp, level, service, correlationId, message y context. */
public final class JsonLogEncoder extends EncoderBase<ILoggingEvent> {

    public static final String CORRELATION_ID = "correlationId";

    private static final byte[] NO_BYTES = new byte[0];

    private String service = "unknown-service";

    public void setService(String service) {
        this.service = service;
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        ObjectNode line = JsonNodeFactory.instance.objectNode()
                .put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString())
                .put("level", event.getLevel().toString())
                .put("service", service);
        String correlationId = event.getMDCPropertyMap().get(CORRELATION_ID);
        if (correlationId != null) {
            line.put(CORRELATION_ID, correlationId);
        }
        line.put("message", event.getFormattedMessage())
                .put("logger", event.getLoggerName());
        ObjectNode context = contextOf(event);
        if (!context.isEmpty()) {
            line.set("context", context);
        }
        IThrowableProxy throwable = event.getThrowableProxy();
        if (throwable != null) {
            line.put("error", ThrowableProxyUtil.asString(throwable));
        }
        return (line + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static ObjectNode contextOf(ILoggingEvent event) {
        ObjectNode context = JsonNodeFactory.instance.objectNode();
        event.getMDCPropertyMap().forEach((key, value) -> {
            if (!CORRELATION_ID.equals(key)) {
                context.put(key, value);
            }
        });
        if (event.getKeyValuePairs() != null) {
            for (KeyValuePair pair : event.getKeyValuePairs()) {
                putValue(context, pair.key, pair.value);
            }
        }
        return context;
    }

    private static void putValue(ObjectNode context, String key, Object value) {
        if (value instanceof Number || value instanceof Boolean) {
            context.putPOJO(key, value);
        } else {
            context.put(key, Objects.toString(value, null));
        }
    }

    @Override
    public byte[] headerBytes() {
        return NO_BYTES;
    }

    @Override
    public byte[] footerBytes() {
        return NO_BYTES;
    }
}
