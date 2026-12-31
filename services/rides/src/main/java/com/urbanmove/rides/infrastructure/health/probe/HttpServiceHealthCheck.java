package com.urbanmove.rides.infrastructure.health.probe;

import com.urbanmove.rides.infrastructure.health.HealthCheck;
import com.urbanmove.rides.infrastructure.health.ProbeResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/** Comprobación no crítica de que un microservicio dependiente responde 200 en `/health`. */
public final class HttpServiceHealthCheck implements HealthCheck {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(2);

    private final String name;
    private final HttpClient http;
    private final URI healthUri;

    public HttpServiceHealthCheck(String name, HttpClient http, URI baseUrl) {
        this.name = Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.http = Objects.requireNonNull(http, "http");
        this.healthUri = appendPath(Objects.requireNonNull(baseUrl, "baseUrl"), "/health");
    }

    @Override
    public String name() {
        return name;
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
        } catch (InterruptedException e) {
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
