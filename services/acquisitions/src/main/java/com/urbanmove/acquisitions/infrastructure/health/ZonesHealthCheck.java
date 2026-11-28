package com.urbanmove.acquisitions.infrastructure.health;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/** Comprueba que zones responde a /health (dependencia no crítica: solo afecta al registro de compras). */
public final class ZonesHealthCheck implements DependencyHealthCheck {
    private final HttpClient http;
    private final URI healthUri;

    public ZonesHealthCheck(HttpClient http, URI zonesUrl) {
        this.http = Objects.requireNonNull(http);
        this.healthUri = zonesUrl.resolve("/health");
    }

    @Override
    public String name() {
        return "zones";
    }

    @Override
    public boolean critical() {
        return false;
    }

    @Override
    public boolean isUp() {
        try {
            return http.send(HttpRequest.newBuilder(healthUri).timeout(Duration.ofSeconds(2)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
        } catch (java.io.IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
