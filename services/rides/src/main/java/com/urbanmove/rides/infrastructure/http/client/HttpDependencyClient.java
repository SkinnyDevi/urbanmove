package com.urbanmove.rides.infrastructure.http.client;

import com.urbanmove.rides.infrastructure.http.context.RequestContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * Cliente HTTP GET para dependencias síncronas: timeout por intento (cabeceras y cuerpo), plazo total acotado
 * (defecto 5 s), reintentos con backoff exponencial y jitter, y reenvío de JWT y `X-Correlation-Id`.
 */
public final class HttpDependencyClient {

    public static final Duration DEFAULT_TOTAL_DEADLINE = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(HttpDependencyClient.class);
    private static final int MAX_ATTEMPTS = 3;
    private static final String DEADLINE_EXCEEDED = "total deadline exceeded";

    private final String dependencyName;
    private final TimedExchange exchange;
    private final String normalizedBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Duration totalDeadline;
    private final Clock clock;
    private final Supplier<RequestContext> requestContextSupplier;

    public HttpDependencyClient(String dependencyName, URI baseUrl, HttpClientSettings settings) {
        this(dependencyName, baseUrl, settings, DEFAULT_TOTAL_DEADLINE, Clock.systemUTC());
    }

    public HttpDependencyClient(
            String dependencyName, URI baseUrl, HttpClientSettings settings, Duration totalDeadline, Clock clock) {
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

    public Result get(String path) {
        URI targetUri = URI.create(normalizedBaseUrl + path);
        HttpRequest request = TimedExchange.request(targetUri, requestContextSupplier.get());
        Instant deadline = clock.instant().plus(totalDeadline);

        String lastProblem = "unknown";
        int executedAttempts = 0;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                lastProblem = DEADLINE_EXCEEDED;
                break;
            }
            executedAttempts++;
            Duration limit = remaining.compareTo(timeout) < 0 ? remaining : timeout;
            switch (attempt(request, limit, path, attempt)) {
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
        return giveUp(path, executedAttempts, lastProblem);
    }

    private Attempt attempt(HttpRequest request, Duration limit, String path, int number) {
        try {
            HttpResponse<String> response = exchange.send(request, limit);
            int status = response.statusCode();
            if (status < 500 && status != 429) {
                return new Attempt.Settled(new Result.Received(status, response.body()));
            }
            warn(path).addKeyValue("attempt", number)
                    .addKeyValue("status", status)
                    .log("Dependency returned transient HTTP error");
            return new Attempt.Retryable("HTTP " + status);
        } catch (IOException e) {
            String problem = e.getClass().getSimpleName();
            warn(path).addKeyValue("attempt", number)
                    .addKeyValue("error", problem)
                    .addKeyValue("reason", e.getMessage())
                    .log("Dependency call failed due to I/O error");
            return new Attempt.Retryable(problem);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            warn(path).log("Dependency call interrupted");
            return new Attempt.Settled(new Result.Unavailable());
        }
    }

    private Result giveUp(String path, int attempts, String reason) {
        warn(path).addKeyValue("attempts", attempts)
                .addKeyValue("reason", reason)
                .log("Dependency unavailable after retries");
        return new Result.Unavailable();
    }

    private LoggingEventBuilder warn(String path) {
        return log.atWarn().addKeyValue("dependency", dependencyName).addKeyValue("path", path);
    }

    /** Espera con jitter antes del siguiente intento; `false` si ya no cabe en el plazo total o se interrumpe. */
    private boolean pause(int attempt, Instant deadline) {
        long maxMs = baseDelay.toMillis() << (attempt - 1);
        long sleepMs = ThreadLocalRandom.current().nextLong(maxMs + 1);
        if (sleepMs >= Duration.between(clock.instant(), deadline).toMillis()) {
            return false;
        }
        try {
            Thread.sleep(sleepMs);
            return true;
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
