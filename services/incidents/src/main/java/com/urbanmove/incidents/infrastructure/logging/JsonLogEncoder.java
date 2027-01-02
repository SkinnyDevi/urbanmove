package com.urbanmove.incidents.infrastructure.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import org.slf4j.event.KeyValuePair;

/** Escribe cada log como una línea JSON con el formato de AGENTS §6.2. */
public final class JsonLogEncoder extends EncoderBase<ILoggingEvent> {

    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final byte[] NOTHING = new byte[0];

    private String service = "";

    /** Lo llama Logback con el elemento `<service>` de su configuración. */
    public void setService(String service) {
        this.service = service;
    }

    @Override
    public byte[] headerBytes() {
        return NOTHING;
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        ObjectNode line = JsonNodeFactory.instance.objectNode()
                .put("timestamp", UTC_MILLIS.format(event.getInstant()))
                .put("level", event.getLevel().toString())
                .put("service", service);
        Optional.ofNullable(event.getMDCPropertyMap().get(CorrelationScope.CORRELATION_ID))
                .ifPresent(correlationId -> line.put(CorrelationScope.CORRELATION_ID, correlationId));
        line.put("message", event.getFormattedMessage()).set("context", contextOf(event));
        return (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
    }

    private static ObjectNode contextOf(ILoggingEvent event) {
        ObjectNode context = JsonNodeFactory.instance.objectNode().put("logger", event.getLoggerName());
        for (KeyValuePair pair : Optional.ofNullable(event.getKeyValuePairs()).orElse(List.of())) {
            switch (pair.value) {
                case Integer number -> context.put(pair.key, number);
                case Long number -> context.put(pair.key, number);
                case Boolean flag -> context.put(pair.key, flag);
                case null -> context.putNull(pair.key);
                default -> context.put(pair.key, pair.value.toString());
            }
        }
        Optional.ofNullable(event.getThrowableProxy())
                .ifPresent(failure -> context.put("exception", ThrowableProxyUtil.asString(failure)));
        return context;
    }

    @Override
    public byte[] footerBytes() {
        return NOTHING;
    }
}
