package com.urbanmove.reservations.infrastructure.health.probe;

import com.urbanmove.reservations.infrastructure.health.HealthCheck;
import com.urbanmove.reservations.infrastructure.health.ProbeResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/** Comprobación no crítica de que el servicio availability responde 200 en /health preservando la ruta base. */
public final class AvailabilityHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final HttpClient http;
    private final URI healthUri;

    public AvailabilityHealthCheck(HttpClient http, URI availabilityUrl) {
        this.http = Objects.requireNonNull(http, "http");
        this.healthUri = appendPath(Objects.requireNonNull(availabilityUrl, "availabilityUrl"), "/health");
    }

    @Override
    public String name() {
        return "availability";
    }

    @Override
    public boolean critical() {
        return false;
    }

    @Override
    public ProbeResult check() {
        HttpRequest request = HttpRequest.newBuilder(healthUri).timeout(PROBE_TIMEOUT).GET().build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status == 200) {
                return new ProbeResult.Up();
            }
            return new ProbeResult.Down("HTTP " + status);
        } catch (IOException e) {
            String message = e.getMessage();
            return new ProbeResult.Down(message == null || message.isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getClass().getSimpleName() + ": " + message);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return new ProbeResult.Down("Interrupted");
        }
    }

    private static URI appendPath(URI base, String suffix) {
        String raw = base.toString();
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return URI.create(raw + suffix);
    }
}
