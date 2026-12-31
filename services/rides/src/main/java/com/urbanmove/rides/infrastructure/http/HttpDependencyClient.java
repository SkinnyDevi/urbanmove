package com.urbanmove.rides.infrastructure.http;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
    private final HttpClient http;
    private final String normalizedBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Duration totalDeadline;
    private final Clock clock;
    private final Supplier<RequestContext> requestContextSupplier;

    public HttpDependencyClient(
            String dependencyName,
            HttpClient http,
            URI baseUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this(
                dependencyName,
                http,
                baseUrl,
                timeout,
                baseDelay,
                DEFAULT_TOTAL_DEADLINE,
                Clock.systemUTC(),
                requestContextSupplier);
    }

    public HttpDependencyClient(
            String dependencyName,
            HttpClient http,
            URI baseUrl,
            Duration timeout,
            Duration baseDelay,
            Duration totalDeadline,
            Clock clock,
            Supplier<RequestContext> requestContextSupplier) {
        this.dependencyName = Objects.requireNonNull(dependencyName, "dependencyName");
        this.http = Objects.requireNonNull(http, "http");
        this.normalizedBaseUrl =
                stripTrailingSlashes(Objects.requireNonNull(baseUrl, "baseUrl").toString());
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.baseDelay = Objects.requireNonNull(baseDelay, "baseDelay");
        this.totalDeadline = Objects.requireNonNull(totalDeadline, "totalDeadline");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.requestContextSupplier = Objects.requireNonNull(requestContextSupplier, "requestContextSupplier");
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
            Duration attemptTimeout = remaining.compareTo(timeout) < 0 ? remaining : timeout;
            executedAttempts++;
            try {
                HttpResponse<String> response = send(buildRequest(targetUri, context), attemptTimeout);
                int status = response.statusCode();
                if (status < 500 && status != 429) {
                    return new Result.Received(status, response.body());
                }
                lastProblem = "HTTP " + status;
                log.atWarn()
                        .addKeyValue("dependency", dependencyName)
                        .addKeyValue("path", path)
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("status", status)
                        .log("Dependency returned transient HTTP error");
            } catch (IOException e) {
                lastProblem = e.getClass().getSimpleName();
                log.atWarn()
                        .addKeyValue("dependency", dependencyName)
                        .addKeyValue("path", path)
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("error", lastProblem)
                        .addKeyValue("reason", e.getMessage())
                        .log("Dependency call failed due to I/O error");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.atWarn()
                        .addKeyValue("dependency", dependencyName)
                        .addKeyValue("path", path)
                        .log("Dependency call interrupted");
                return new Result.Unavailable();
            }
            if (attempt < MAX_ATTEMPTS && !pause(attempt, deadline)) {
                lastProblem = DEADLINE_EXCEEDED;
                break;
            }
        }
        log.atWarn()
                .addKeyValue("dependency", dependencyName)
                .addKeyValue("path", path)
                .addKeyValue("attempts", executedAttempts)
                .addKeyValue("reason", lastProblem)
                .log("Dependency unavailable after retries");
        return new Result.Unavailable();
    }

    /**
     * `HttpRequest.timeout` solo cubre hasta las cabeceras, así que el plazo se aplica esperando la respuesta completa.
     * Al vencer se cancela el intercambio todavía pendiente, lo que cierra la conexión en vez de dejarla abierta.
     */
    private HttpResponse<String> send(HttpRequest request, Duration attemptTimeout)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(attemptTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw new HttpTimeoutException("request timed out after " + attemptTimeout.toMillis() + " ms");
        } catch (InterruptedException e) {
            exchange.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException("Unexpected HTTP execution failure", e.getCause());
        }
    }

    private static HttpRequest buildRequest(URI targetUri, RequestContext context) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri).GET();
        if (context != null) {
            if (context.authorizationHeader() != null && !context.authorizationHeader().isBlank()) {
                builder.header("Authorization", context.authorizationHeader());
            }
            if (context.correlationId() != null && !context.correlationId().isBlank()) {
                builder.header("X-Correlation-Id", context.correlationId());
            }
        }
        return builder.build();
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
        } catch (InterruptedException e) {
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

    public sealed interface Result permits Result.Received, Result.Unavailable {

        record Received(int status, String body) implements Result {
        }

        record Unavailable() implements Result {
        }
    }
}
