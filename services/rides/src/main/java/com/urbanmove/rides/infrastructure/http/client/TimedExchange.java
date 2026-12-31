package com.urbanmove.rides.infrastructure.http.client;

import com.urbanmove.rides.infrastructure.http.context.RequestContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Un GET con las cabeceras del llamante y un plazo que cubre la respuesta completa. */
final class TimedExchange {

    private final HttpClient http;

    TimedExchange(HttpClient http) {
        this.http = http;
    }

    static HttpRequest request(URI targetUri, RequestContext context) {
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

    /**
     * `HttpRequest.timeout` solo cubre hasta las cabeceras, así que el plazo se aplica esperando la respuesta completa.
     * Al vencer se cancela el intercambio todavía pendiente, lo que cierra la conexión en vez de dejarla abierta.
     */
    HttpResponse<String> send(HttpRequest request, Duration limit) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw new HttpTimeoutException("request timed out after " + limit.toMillis() + " ms");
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
}
