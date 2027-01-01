package com.urbanmove.reservations.infrastructure.config;

import com.urbanmove.reservations.infrastructure.out.events.SnsOutboxPublisher;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Servicio en marcha, para pruebas de integración y apagado limpio. */
public final class RuntimeComponents implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RuntimeComponents.class);

    private final Javalin http;
    private final SnsOutboxPublisher outboxPublisher;
    private final OpenedResources resources;

    RuntimeComponents(Javalin http, SnsOutboxPublisher outboxPublisher, OpenedResources resources) {
        this.http = http;
        this.outboxPublisher = outboxPublisher;
        this.resources = resources;
    }

    public int port() {
        return http.port();
    }

    public int relayOutboxNow() {
        return outboxPublisher.relayPending();
    }

    @Override
    public void close() {
        resources.close();
        log.info("Reservations service stopped");
    }
}
