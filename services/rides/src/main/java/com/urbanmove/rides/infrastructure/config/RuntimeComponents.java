package com.urbanmove.rides.infrastructure.config;

import com.urbanmove.rides.infrastructure.out.events.SnsOutboxPublisher;
import io.javalin.Javalin;
import java.util.concurrent.ScheduledExecutorService;

/** Recursos vivos del servicio para pruebas de integración y apagado limpio. */
public final class RuntimeComponents implements AutoCloseable {

    private final Javalin app;
    private final SnsOutboxPublisher outboxPublisher;
    private final ScheduledExecutorService outboxScheduler;
    private final AwsResources aws;

    RuntimeComponents(
            Javalin app,
            SnsOutboxPublisher outboxPublisher,
            ScheduledExecutorService outboxScheduler,
            AwsResources aws) {
        this.app = app;
        this.outboxPublisher = outboxPublisher;
        this.outboxScheduler = outboxScheduler;
        this.aws = aws;
    }

    public int port() {
        return app.port();
    }

    public SnsOutboxPublisher outboxPublisher() {
        return outboxPublisher;
    }

    @Override
    public void close() {
        app.stop();
        RidesApplication.shutdownExecutor(outboxScheduler);
        aws.close();
    }
}
