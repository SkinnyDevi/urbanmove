package com.urbanmove.profiles.infrastructure.out.zones;

import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.out.zones.ZoneCatalog;
import com.urbanmove.profiles.infrastructure.http.RequestContext;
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

/** Adaptador HTTP del puerto ZoneCatalog con timeout de 3 s y reintentos con backoff exponencial y jitter. */
public final class HttpZoneCatalog implements ZoneCatalog {

    private static final Logger log = LoggerFactory.getLogger(HttpZoneCatalog.class);
    private static final int MAX_ATTEMPTS = 3;

    private final HttpClient http;
    private final String normalizedZonesBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Supplier<RequestContext> requestContextSupplier;

    public HttpZoneCatalog(
            HttpClient http,
            URI zonesUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this.http = Objects.requireNonNull(http, "http");
        this.normalizedZonesBaseUrl = stripTrailingSlashes(Objects.requireNonNull(zonesUrl, "zonesUrl").toString());
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.baseDelay = Objects.requireNonNull(baseDelay, "baseDelay");
        this.requestContextSupplier = Objects.requireNonNull(requestContextSupplier, "requestContextSupplier");
    }

    @Override
    public ZoneCheckResult checkExists(ZoneId zoneId) {
        URI targetUri = URI.create(normalizedZonesBaseUrl + "/zones/" + zoneId.value());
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
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status == 200) {
                    return ZoneCheckResult.EXISTS;
                }
                if (status == 404) {
                    return ZoneCheckResult.NOT_FOUND;
                }
                lastProblem = "HTTP " + status;
                if (status < 500 && status != 429) {
                    log.atWarn()
                            .addKeyValue("zoneId", zoneId.value())
                            .addKeyValue("status", status)
                            .log("Zones check failed with non-retryable status");
                    return ZoneCheckResult.UNAVAILABLE;
                }
                log.atWarn()
                        .addKeyValue("zoneId", zoneId.value())
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("status", status)
                        .log("Zones check returned transient error");
            } catch (IOException e) {
                lastProblem = e.getClass().getSimpleName();
                log.atWarn()
                        .addKeyValue("zoneId", zoneId.value())
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("error", lastProblem)
                        .addKeyValue("reason", e.getMessage())
                        .log("Zones check failed due to I/O error");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.atWarn()
                        .addKeyValue("zoneId", zoneId.value())
                        .log("Zones check interrupted");
                return ZoneCheckResult.UNAVAILABLE;
            }
            if (attempt < MAX_ATTEMPTS && !pause(attempt)) {
                return ZoneCheckResult.UNAVAILABLE;
            }
        }
        log.atWarn()
                .addKeyValue("zoneId", zoneId.value())
                .addKeyValue("attempts", MAX_ATTEMPTS)
                .addKeyValue("reason", lastProblem)
                .log("Zones service unavailable after retries");
        return ZoneCheckResult.UNAVAILABLE;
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
}
