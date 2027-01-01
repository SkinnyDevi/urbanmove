package com.urbanmove.reservations.infrastructure.http.client;

import com.urbanmove.reservations.infrastructure.http.context.RequestContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * GET a una dependencia síncrona: timeout por intento, plazo total acotado, reintentos con backoff exponencial y
 * jitter, y reenvío de JWT y `X-Correlation-Id`.
 */
public final class HttpDependencyClient {

    private static final int MAX_ATTEMPTS = 3;
    private static final String DEADLINE_EXCEEDED = "total deadline exceeded";

    private final Logger log;
    private final String dependencyName;
    private final TimedExchange exchange;
    private final String normalizedBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Duration totalDeadline;
    private final Clock clock;
    private final Supplier<RequestContext> requestContextSupplier;

    /** El `log` lo aporta el adaptador para que las trazas salgan con su nombre. */
    public HttpDependencyClient(
            Logger log,
            String dependencyName,
            URI baseUrl,
            HttpClientSettings settings,
            Duration totalDeadline,
            Clock clock) {
        this.log = Objects.requireNonNull(log, "log");
        this.dependencyName = Objects.requireNonNull(dependencyName, "dependencyName");
        Objects.requireNonNull(settings, "settings");
        this.exchange = new TimedExchange(Objects.requireNonNull(settings.http(), "http"));
        this.normalizedBaseUrl =
                stripTrailingSlashes(Objects.requireNonNull(baseUrl, "baseUrl").toString());
        this.timeout = Objects.requireNonNull(settings.timeout(), "timeout");
        this.baseDelay = Objects.requireNonNull(settings.baseDelay(), "baseDelay");
        this.totalDeadline = Objects.requireNonNull(totalDeadline, "totalDeadline");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.requestContextSupplier =
                Objects.requireNonNull(settings.requestContext(), "requestContextSupplier");
        requireValidTimings();
    }

    private void requireValidTimings() {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (baseDelay.isNegative()) {
            throw new IllegalArgumentException("baseDelay must be >= 0");
        }
        if (totalDeadline.isNegative() || totalDeadline.isZero()) {
            throw new IllegalArgumentException("totalDeadline must be positive");
        }
    }

    /** `subjectKey` y `subject` identifican en las trazas el recurso consultado. */
    public Result get(String path, String subjectKey, String subject) {
        Supplier<LoggingEventBuilder> warn = () -> log.atWarn().addKeyValue(subjectKey, subject);
        URI targetUri = URI.create(normalizedBaseUrl + path);
        RequestContext context = requestContextSupplier.get();
        Instant deadline = clock.instant().plus(totalDeadline);

        String lastProblem = "unknown";
        int executedAttempts = 0;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                lastProblem = DEADLINE_EXCEEDED;
                break;
            }
            Duration limit = remaining.compareTo(timeout) < 0 ? remaining : timeout;
            executedAttempts++;
            switch (attempt(targetUri, limit, context, attempt, warn)) {
                case Attempt.Settled(var result) -> {
                    return result;
                }
                case Attempt.Retryable(var problem) -> lastProblem = problem;
            }
            if (attempt < MAX_ATTEMPTS && !pause(attempt, deadline)) {
                lastProblem = DEADLINE_EXCEEDED;
                break;
            }
        }
        return giveUp(warn, executedAttempts, lastProblem);
    }

    private Attempt attempt(
            URI targetUri, Duration limit, RequestContext context, int number, Supplier<LoggingEventBuilder> warn) {
        try {
            HttpResponse<String> response = exchange.send(TimedExchange.request(targetUri, limit, context), limit);
            int status = response.statusCode();
            if (status < 500 && status != 429) {
                return new Attempt.Settled(new Result.Received(status, response.body()));
            }
            warn.get()
                    .addKeyValue("attempt", number)
                    .addKeyValue("status", status)
                    .log(dependencyName + " check returned transient error");
            return new Attempt.Retryable("HTTP " + status);
        } catch (IOException e) {
            String problem = e.getClass().getSimpleName();
            warn.get()
                    .addKeyValue("attempt", number)
                    .addKeyValue("error", problem)
                    .addKeyValue("reason", e.getMessage())
                    .log(dependencyName + " check failed due to I/O error");
            return new Attempt.Retryable(problem);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            warn.get().log(dependencyName + " check interrupted");
            return new Attempt.Settled(new Result.Unavailable());
        }
    }

    private Result giveUp(Supplier<LoggingEventBuilder> warn, int attempts, String reason) {
        warn.get()
                .addKeyValue("attempts", attempts)
                .addKeyValue("reason", reason)
                .log(dependencyName + " service unavailable after retries");
        return new Result.Unavailable();
    }

    /** Espera con jitter antes del siguiente intento; `false` si ya no cabe en el plazo total o se interrumpe. */
    private boolean pause(int attempt, Instant deadline) {
        Duration remaining = Duration.between(clock.instant(), deadline);
        if (remaining.isNegative() || remaining.isZero()) {
            return false;
        }
        long maxMs = Math.max(0L, baseDelay.toMillis() << (attempt - 1));
        if (maxMs == 0L) {
            return true;
        }
        long sleepMs = ThreadLocalRandom.current().nextLong(maxMs + 1);
        if (sleepMs >= remaining.toMillis()) {
            return false;
        }
        try {
            Thread.sleep(sleepMs);
            return clock.instant().isBefore(deadline);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String stripTrailingSlashes(String raw) {
        String normalized = raw;
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /** Respuesta definitiva de la dependencia, o su indisponibilidad. */
    public sealed interface Result {

        record Received(int status, String body) implements Result {}

        record Unavailable() implements Result {}
    }

    /** Desenlace de un intento: o ya hay respuesta o se puede reintentar. */
    private sealed interface Attempt {

        record Settled(Result result) implements Attempt {}

        record Retryable(String problem) implements Attempt {}
    }
}
