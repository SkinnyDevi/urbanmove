package com.urbanmove.rides.infrastructure.http;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Cliente HTTP GET para dependencias síncronas con timeout de 3 s, reenvío de JWT/correlationId y reintentos con backoff+jitter. */
public final class HttpDependencyClient {

    private static final Logger log = LoggerFactory.getLogger(HttpDependencyClient.class);
    private static final int MAX_ATTEMPTS = 3;

    private final String dependencyName;
    private final HttpClient http;
    private final String normalizedBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Supplier<RequestContext> requestContextSupplier;

    public HttpDependencyClient(
            String dependencyName,
            HttpClient http,
            URI baseUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this.dependencyName = Objects.requireNonNull(dependencyName, "dependencyName");
        this.http = Objects.requireNonNull(http, "http");
        this.normalizedBaseUrl =
                stripTrailingSlashes(Objects.requireNonNull(baseUrl, "baseUrl").toString());
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.baseDelay = Objects.requireNonNull(baseDelay, "baseDelay");
        this.requestContextSupplier = Objects.requireNonNull(requestContextSupplier, "requestContextSupplier");
    }

    public Result get(String path) {
        URI targetUri = URI.create(normalizedBaseUrl + path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(timeout)
                .GET();
        RequestContext context = requestContextSupplier.get();
        if (context != null) {
            if (context.authorizationHeader() != null && !context.authorizationHeader().isBlank()) {
                builder.header("Authorization", context.authorizationHeader());
            }
            if (context.correlationId() != null && !context.correlationId().isBlank()) {
                builder.header("X-Correlation-Id", context.correlationId());
            }
        }
        HttpRequest request = builder.build();

        String lastProblem = "unknown";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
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
            if (attempt < MAX_ATTEMPTS && !pause(attempt)) {
                return new Result.Unavailable();
            }
        }
        log.atWarn()
                .addKeyValue("dependency", dependencyName)
                .addKeyValue("path", path)
                .addKeyValue("attempts", MAX_ATTEMPTS)
                .addKeyValue("reason", lastProblem)
                .log("Dependency unavailable after retries");
        return new Result.Unavailable();
    }

    private boolean pause(int attempt) {
        long maxMs = Math.max(0L, baseDelay.toMillis() << (attempt - 1));
        if (maxMs == 0L) {
            return true;
        }
        long sleepMs = ThreadLocalRandom.current().nextLong(maxMs + 1);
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
