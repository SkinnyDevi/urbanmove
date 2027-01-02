package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.infrastructure.http.reply.HttpReply;
import com.urbanmove.incidents.infrastructure.http.reply.NoReply;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Una sola llamada HTTP por petición, con un tiempo máximo que incluye el cuerpo. */
public final class TimedHttpClient implements AutoCloseable {

    public static final Duration MAX_TIMEOUT = Duration.ofSeconds(3);

    private final HttpClient http;
    private final Duration timeout;

    static {
        sendEachRequestOnlyOnce();
    }

    public TimedHttpClient(Duration timeout) {
        if (!timeout.isPositive() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("timeout must be > 0 and <= " + MAX_TIMEOUT);
        }
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(timeout)
                .build();
    }

    public HttpReply send(HttpRequest request) {
        return send(request, timeout);
    }

    /** Espera como mucho `available` si es menor que el tiempo máximo, y sin tiempo disponible no llama. */
    public HttpReply send(HttpRequest request, Duration available) {
        if (!available.isPositive()) {
            return new NoReply("no time left to call");
        }
        return sendWithin(available.compareTo(timeout) < 0 ? available : timeout, request);
    }

    /** Abandona las llamadas en curso y cierra todas las conexiones. */
    @Override
    public void close() {
        http.shutdownNow();
    }

    private HttpReply sendWithin(Duration limit, HttpRequest request) {
        CompletableFuture<HttpResponse<String>> exchange =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            HttpResponse<String> response = exchange.get(limit.toNanos(), TimeUnit.NANOSECONDS);
            return new Received(response.statusCode(), response.body());
        } catch (TimeoutException late) {
            return abandon(exchange, "no complete reply in " + limit.toMillis() + " ms");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return abandon(exchange, "interrupted");
        } catch (ExecutionException failed) {
            return new NoReply(causesOf(failed));
        }
    }

    /** Cancelar un intercambio pendiente cierra su conexión. */
    private static HttpReply abandon(CompletableFuture<?> exchange, String reason) {
        exchange.cancel(true);
        return new NoReply(reason);
    }

    /** Solo los tipos: un mensaje podría repetir lo que envió el servidor. */
    private static String causesOf(ExecutionException failure) {
        return Stream.iterate(failure.getCause(), Objects::nonNull, Throwable::getCause)
                .map(cause -> cause.getClass().getSimpleName())
                .collect(Collectors.joining(" <- "));
    }

    /** El JDK repite por su cuenta un GET si el servidor corta sin responder, y solo se evita con esta propiedad. */
    private static void sendEachRequestOnlyOnce() {
        System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
    }
}
