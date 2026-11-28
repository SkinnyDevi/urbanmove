package com.urbanmove.telemetrysim.infrastructure.http;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/** Llamadas HTTP con timeout de 3 s y hasta 3 intentos con espera exponencial y jitter (AGENTS.md 6.4). */
public final class HttpCaller {
    private static final int ATTEMPTS = 3;

    private final HttpClient http;
    private final Duration timeout;
    private final ServiceToken token;
    private final Duration baseDelay;

    public HttpCaller(HttpClient http, Duration timeout, ServiceToken token, Duration baseDelay) {
        this.http = Objects.requireNonNull(http);
        this.timeout = Objects.requireNonNull(timeout);
        this.token = Objects.requireNonNull(token);
        this.baseDelay = Objects.requireNonNull(baseDelay);
    }

    public static final class CallFailedException extends RuntimeException {
        public CallFailedException(String message) {
            super(message);
        }
    }

    public String get(URI uri) {
        return call(HttpRequest.newBuilder(uri).GET());
    }

    public String post(URI uri, String body) {
        return call(HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private String call(HttpRequest.Builder builder) {
        String problem = "";
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            HttpRequest request = builder.copy().timeout(timeout).header("Authorization", token.bearer())
                    .header("X-Correlation-Id", java.util.UUID.randomUUID().toString()).build();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() / 100 == 2) {
                    return response.body();
                }
                problem = "HTTP " + response.statusCode() + " " + response.body();
                if (response.statusCode() < 500 && response.statusCode() != 429) {
                    break;
                }
            } catch (IOException e) {
                problem = e.getClass().getSimpleName() + " " + e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CallFailedException("interrupted");
            }
            if (attempt < ATTEMPTS) {
                pause(attempt);
            }
        }
        throw new CallFailedException(builder.build().uri() + ": " + problem);
    }

    private void pause(int attempt) {
        long cap = baseDelay.toMillis() << (attempt - 1);
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(cap + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
