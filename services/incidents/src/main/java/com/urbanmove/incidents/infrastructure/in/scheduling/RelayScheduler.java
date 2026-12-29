package com.urbanmove.incidents.infrastructure.in.scheduling;

import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import com.urbanmove.incidents.architecture.ports.in.relay.UnexpectedRelayException;
import com.urbanmove.incidents.infrastructure.logging.CorrelationScope;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Barre periódicamente, en un solo hilo, los relés vencidos hasta que se cierra. */
public final class RelayScheduler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RelayScheduler.class);
    private static final int RELAYS_PER_SWEEP = 10;

    private final RelayPendingIncidents relays;
    private final SweepTiming timing;
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("maintenance-relay").daemon().factory());
    private volatile boolean closing;

    private RelayScheduler(RelayPendingIncidents relays, SweepTiming timing) {
        this.relays = Objects.requireNonNull(relays, "relays");
        this.timing = Objects.requireNonNull(timing, "timing");
    }

    /** Empieza el primer barrido de inmediato. */
    public static RelayScheduler start(RelayPendingIncidents relays, SweepTiming timing) {
        RelayScheduler scheduler = new RelayScheduler(relays, timing);
        scheduler.sweeper.scheduleWithFixedDelay(
                scheduler::sweepSafely, 0, timing.pause().toNanos(), TimeUnit.NANOSECONDS);
        return scheduler;
    }

    /** No empieza más relés y da tiempo a guardar el que está en marcha antes de interrumpirlo. */
    @Override
    public void close() {
        closing = true;
        sweeper.shutdown();
        if (!isFinishedInTime()) {
            log.atWarn().log("Maintenance relay interrupted because it did not finish before closing");
            sweeper.shutdownNow();
        }
    }

    private boolean isFinishedInTime() {
        try {
            return sweeper.awaitTermination(timing.closingWait().toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Una excepción sin capturar cancelaría todos los barridos siguientes. */
    private void sweepSafely() {
        try {
            sweep();
        } catch (UnexpectedRelayException failure) {
            logFailureOf(failure);
        } catch (Throwable unexpected) {
            log.atError().setCause(unexpected).log("Maintenance relay sweep failed unexpectedly");
        }
    }

    private static void logFailureOf(UnexpectedRelayException failure) {
        try (CorrelationScope ignored = CorrelationScope.open(failure.correlationId())) {
            log.atError()
                    .setCause(failure.getCause())
                    .addKeyValue("incidentId", failure.incidentId().value())
                    .log("Maintenance relay failed unexpectedly");
        }
    }

    private void sweep() {
        int remaining = RELAYS_PER_SWEEP;
        while (remaining > 0 && !closing && relayNext()) {
            remaining--;
        }
    }

    /** Los pide de uno en uno para poder parar entre dos relés; devuelve si había alguno. */
    private boolean relayNext() {
        AtomicBoolean found = new AtomicBoolean();
        relays.execute(1, outcome -> {
            found.set(true);
            new OutcomeLogEntry(outcome).write();
        });
        return found.get();
    }

    /** Pausa entre dos barridos y tiempo que se da al relé en marcha para terminar al cerrar. */
    public record SweepTiming(Duration pause, Duration closingWait) {

        public SweepTiming {
            if (!pause.isPositive() || !closingWait.isPositive()) {
                throw new IllegalArgumentException("pause and closingWait must be > 0");
            }
        }

        public static SweepTiming standard() {
            return new SweepTiming(Duration.ofSeconds(5), Duration.ofSeconds(8));
        }
    }
}
