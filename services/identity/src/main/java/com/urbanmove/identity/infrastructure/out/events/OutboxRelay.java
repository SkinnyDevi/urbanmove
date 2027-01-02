package com.urbanmove.identity.infrastructure.out.events;

import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reintenta periódicamente los eventos que no se pudieron publicar al guardarse. */
public final class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxStore outbox;
    private final SnsOutboxPublisher publisher;

    public OutboxRelay(OutboxStore outbox, SnsOutboxPublisher publisher) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    public void start(ScheduledExecutorService scheduler, int intervalSeconds) {
        scheduler.scheduleWithFixedDelay(this::relayOrLog, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    /** Devuelve cuántos ha publicado; los que vuelven a fallar no cuentan. */
    public int relayPending() {
        int published = outbox.pending().mapToInt(entry -> publisher.publish(entry) ? 1 : 0).sum();
        if (published > 0) {
            log.atInfo().addKeyValue("published", published).log("Pending events relayed");
        }
        return published;
    }

    /** Una excepción sin capturar cancelaría las siguientes ejecuciones del planificador. */
    private void relayOrLog() {
        try {
            relayPending();
        } catch (RuntimeException e) {
            log.atWarn()
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .addKeyValue("reason", e.getMessage())
                    .log("Outbox relay failed, will retry");
        }
    }
}
