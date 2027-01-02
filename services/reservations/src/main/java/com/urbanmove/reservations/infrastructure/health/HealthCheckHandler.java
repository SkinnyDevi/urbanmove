package com.urbanmove.reservations.infrastructure.health;

import io.javalin.http.Context;
import io.javalin.http.Handler;
import io.javalin.http.HttpStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Manejador HTTP de GET /health: ejecuta las sondas en paralelo con timeout total acotado (<= 2 s). */
public final class HealthCheckHandler implements Handler {

    public static final Duration DEFAULT_TOTAL_TIMEOUT = Duration.ofSeconds(2);

    private static final Logger log = LoggerFactory.getLogger(HealthCheckHandler.class);

    private final String service;
    private final List<HealthCheck> checks;
    private final Duration totalTimeout;

    public HealthCheckHandler(String service, List<HealthCheck> checks) {
        this(service, checks, DEFAULT_TOTAL_TIMEOUT);
    }

    public HealthCheckHandler(String service, List<HealthCheck> checks, Duration totalTimeout) {
        this.service = Objects.requireNonNull(service, "service");
        this.checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        this.totalTimeout = Objects.requireNonNull(totalTimeout, "totalTimeout");
        if (totalTimeout.isZero() || totalTimeout.isNegative()) {
            throw new IllegalArgumentException("totalTimeout must be positive");
        }
    }

    @Override
    public void handle(Context ctx) {
        Map<String, String> results = new LinkedHashMap<>();
        boolean allCriticalUp = runChecks(results);
        ctx.status(allCriticalUp ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .json(new HealthResponse(allCriticalUp ? "UP" : "DOWN", service, results));
    }

    /** Lanza las sondas en paralelo y anota cada resultado; {@code false} si falla alguna crítica. */
    private boolean runChecks(Map<String, String> results) {
        long deadlineNanos = System.nanoTime() + totalTimeout.toNanos();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            boolean allCriticalUp = true;
            for (SubmittedCheck entry : submit(executor)) {
                // `&=` no cortocircuita: las sondas siguientes se anotan aunque ya haya fallado una crítica.
                allCriticalUp &= recordOutcome(entry.check(), awaitOutcome(entry.future(), deadlineNanos), results);
            }
            return allCriticalUp;
        } finally {
            executor.shutdownNow();
        }
    }

    private List<SubmittedCheck> submit(ExecutorService executor) {
        List<SubmittedCheck> submitted = new ArrayList<>(checks.size());
        for (HealthCheck check : checks) {
            submitted.add(new SubmittedCheck(check, executor.submit(check::check)));
        }
        return submitted;
    }

    private boolean recordOutcome(HealthCheck check, ProbeResult outcome, Map<String, String> results) {
        return switch (outcome) {
            case ProbeResult.Up _ -> {
                results.put(check.name(), "UP");
                yield true;
            }
            case ProbeResult.Down(String reason) -> {
                results.put(check.name(), "DOWN");
                log.atWarn()
                        .addKeyValue("dependency", check.name())
                        .addKeyValue("reason", reason)
                        .log("Health check reported DOWN");
                yield !check.critical();
            }
        };
    }

    private ProbeResult awaitOutcome(Future<ProbeResult> future, long deadlineNanos) {
        long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
        try {
            ProbeResult result = future.get(remainingNanos, TimeUnit.NANOSECONDS);
            return result != null ? result : new ProbeResult.Down("Health check returned null");
        } catch (TimeoutException _) {
            future.cancel(true);
            return new ProbeResult.Down("Timed out after " + totalTimeout.toMillis() + " ms");
        } catch (CancellationException _) {
            return new ProbeResult.Down("Cancelled");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String message = cause.getMessage();
            return new ProbeResult.Down(
                    message == null || message.isBlank() ? cause.getClass().getSimpleName() : message);
        } catch (InterruptedException _) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return new ProbeResult.Down("Interrupted while waiting for health check");
        }
    }

    private record SubmittedCheck(HealthCheck check, Future<ProbeResult> future) {}

    /** Respuesta JSON conforme a common.yaml#/components/schemas/Health. */
    public record HealthResponse(String status, String service, Map<String, String> checks) {}
}
