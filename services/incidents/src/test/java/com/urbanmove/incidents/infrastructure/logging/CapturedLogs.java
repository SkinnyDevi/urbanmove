package com.urbanmove.incidents.infrastructure.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.joran.spi.JoranException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Logs del servicio o de uno de sus paquetes, desde DEBUG y con el MDC que tenía cada uno al escribirse. */
public final class CapturedLogs extends AppenderBase<ILoggingEvent> implements AutoCloseable {

    private static final String SERVICE = "com.urbanmove.incidents";

    private final Logger logger;
    private final List<ILoggingEvent> all = new CopyOnWriteArrayList<>();
    private final LinkedBlockingQueue<ILoggingEvent> unread = new LinkedBlockingQueue<>();

    private CapturedLogs(Logger logger) {
        this.logger = logger;
    }

    /** Todos los del servicio, vengan del paquete que vengan. */
    public static CapturedLogs ofService() {
        return of(SERVICE);
    }

    public static CapturedLogs of(Package source) {
        return of(source.getName());
    }

    private static CapturedLogs of(String loggerName) {
        CapturedLogs logs = new CapturedLogs((Logger) LoggerFactory.getLogger(loggerName));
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

    /** Líneas que escribiría el servicio en producción, con su `logback.xml`; al cerrarse vuelve la de los tests. */
    public record ProductionLogs(ByteArrayOutputStream output) implements AutoCloseable {

        public static ProductionLogs start() {
            LoggerContext context = configureWith("src/main/resources/logback.xml");
            var console = (ConsoleAppender<ILoggingEvent>)
                    context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("STDOUT");
            ProductionLogs logs = new ProductionLogs(new ByteArrayOutputStream());
            console.setOutputStream(logs.output());
            return logs;
        }

        public List<String> lines() {
            return output.toString(StandardCharsets.UTF_8).lines().toList();
        }

        private static LoggerContext configureWith(String file) {
            LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
            context.reset();
            JoranConfigurator configurator = new JoranConfigurator();
            configurator.setContext(context);
            try {
                configurator.doConfigure(file);
            } catch (JoranException invalid) {
                throw new IllegalStateException("Cannot read " + file, invalid);
            }
            return context;
        }

        @Override
        public void close() {
            configureWith("src/test/resources/logback-test.xml");
        }
    }
}
