package com.urbanmove.acquisitions.infrastructure.zones;

import com.urbanmove.acquisitions.application.ZonesUnavailableException;
import com.urbanmove.acquisitions.application.port.ZoneCatalog;
import com.urbanmove.acquisitions.domain.ZoneId;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** Pregunta a zones si existe una zona: timeout de 3 s y hasta 3 intentos con espera exponencial y jitter. */
public final class HttpZoneCatalog implements ZoneCatalog {
    private static final int ATTEMPTS = 3;

    private final HttpClient http;
    private final URI zonesUrl;
    private final Duration timeout;
    private final Duration baseDelay;

    public HttpZoneCatalog(HttpClient http, URI zonesUrl, Duration timeout, Duration baseDelay) {
        this.http = Objects.requireNonNull(http);
        this.zonesUrl = Objects.requireNonNull(zonesUrl);
        this.timeout = Objects.requireNonNull(timeout);
        this.baseDelay = Objects.requireNonNull(baseDelay);
    }

    @Override
    public boolean exists(ZoneId zone, String bearer, String correlationId) {
        HttpRequest request = HttpRequest.newBuilder(zonesUrl.resolve("/zones/" + zone.value())).timeout(timeout)
                .header("Authorization", bearer).header("X-Correlation-Id", correlationId).GET().build();
        String problem = "";
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status == 200) {
                    return true;
                }
                if (status == 404) {
                    return false;
                }
                problem = "HTTP " + status;
                if (status < 500 && status != 429) {
                    break;
                }
            } catch (IOException e) {
                problem = e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (attempt < ATTEMPTS) {
                pause(attempt);
            }
        }
        throw new ZonesUnavailableException("zones did not answer (" + problem + "); retry with the same Idempotency-Key");
    }

    private void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong((baseDelay.toMillis() << (attempt - 1)) + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
