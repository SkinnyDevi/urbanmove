package com.urbanmove.reservations.infrastructure.http.client;

import com.urbanmove.reservations.infrastructure.http.context.RequestContext;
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

    static HttpRequest request(URI targetUri, Duration requestTimeout, RequestContext context) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(targetUri)
                .timeout(requestTimeout)
                .GET();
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
     */
    HttpResponse<String> send(HttpRequest request, Duration limit) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return future.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException _) {
            // Solo cancelar un intercambio aún pendiente cierra la conexión (orTimeout lo daría por completado).
            future.cancel(true);
            throw new HttpTimeoutException("request timed out after " + limit.toMillis() + " ms");
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("Unexpected HTTP execution failure", cause);
        }
    }
}
