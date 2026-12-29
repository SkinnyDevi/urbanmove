package com.urbanmove.incidents;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.joran.spi.JoranException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Líneas que escribiría el servicio en producción, con su `logback.xml`; al cerrarse vuelve la de los tests. */
public record ProductionLogs(ByteArrayOutputStream output) implements AutoCloseable {

    public static ProductionLogs start() {
        LoggerContext context = configureWith("src/main/resources/logback.xml");
        var console = (ConsoleAppender<ILoggingEvent>) context.getLogger(Logger.ROOT_LOGGER_NAME).getAppender("STDOUT");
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
