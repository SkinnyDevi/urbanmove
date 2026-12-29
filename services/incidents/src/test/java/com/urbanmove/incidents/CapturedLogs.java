package com.urbanmove.incidents;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Logs de un paquete del servicio, desde DEBUG y con el MDC que tenía cada uno al escribirse. */
public final class CapturedLogs extends AppenderBase<ILoggingEvent> implements AutoCloseable {

    private final Logger logger;
    private final List<ILoggingEvent> all = new CopyOnWriteArrayList<>();
    private final LinkedBlockingQueue<ILoggingEvent> unread = new LinkedBlockingQueue<>();

    private CapturedLogs(Logger logger) {
        this.logger = logger;
    }

    public static CapturedLogs of(Package source) {
        CapturedLogs logs = new CapturedLogs((Logger) LoggerFactory.getLogger(source.getName()));
        logs.start();
        logs.logger.setLevel(Level.DEBUG);
        logs.logger.addAppender(logs);
        return logs;
    }

    @Override
    protected void append(ILoggingEvent event) {
        event.prepareForDeferredProcessing();
        all.add(event);
        unread.add(event);
    }

    public List<ILoggingEvent> all() {
        return all;
    }

    /** Espera el siguiente log que aún no se ha leído. */
    public ILoggingEvent next() throws InterruptedException {
        ILoggingEvent event = unread.poll(10, TimeUnit.SECONDS);
        if (event == null) {
            throw new AssertionError("No more logs after " + all);
        }
        return event;
    }

    public static Map<String, Object> fieldsOf(ILoggingEvent event) {
        Map<String, Object> fields = new HashMap<>();
        event.getKeyValuePairs().forEach(pair -> fields.put(pair.key, pair.value));
        return fields;
    }

    @Override
    public void close() {
        logger.detachAppender(this);
        logger.setLevel(null);
    }
}
