package com.urbanmove.reservationexpiration.infrastructure.out.reservations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservationexpiration.architecture.model.expiration.BatchSize;
import com.urbanmove.reservationexpiration.architecture.model.expiration.ExpirationBatch;
import com.urbanmove.reservationexpiration.architecture.ports.out.reservations.ReservationsExpirationClient;
import com.urbanmove.reservationexpiration.infrastructure.http.RetryPolicy;
import com.urbanmove.reservationexpiration.infrastructure.security.ServiceTokenIssuer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP de POST /reservations/expirations con JWT de servicio recién firmado, timeout total y reintentos. */
public final class HttpReservationsExpirationClient implements ReservationsExpirationClient {

    private static final Logger log = LoggerFactory.getLogger(HttpReservationsExpirationClient.class);
    private static final String EXPIRATIONS_PATH = "/reservations/expirations";

    private final HttpClient http;
    private final URI expirationsUri;
    private final Duration timeout;
    private final ServiceTokenIssuer tokenIssuer;
    private final RetryPolicy retryPolicy;
    private final ObjectMapper json;
    private final Consumer<Duration> sleeper;

    public HttpReservationsExpirationClient(
            HttpClient http,
            URI reservationsUrl,
            Duration timeout,
            ServiceTokenIssuer tokenIssuer,
            RetryPolicy retryPolicy,
            ObjectMapper json) {
        this(http, reservationsUrl, timeout, tokenIssuer, retryPolicy, json, HttpReservationsExpirationClient::sleep);
    }

    public HttpReservationsExpirationClient(
            HttpClient http,
            URI reservationsUrl,
            Duration timeout,
            ServiceTokenIssuer tokenIssuer,
            RetryPolicy retryPolicy,
            ObjectMapper json,
            Consumer<Duration> sleeper) {
        this.http = Objects.requireNonNull(http, "http");
        this.expirationsUri = resolveExpirationsUri(Objects.requireNonNull(reservationsUrl, "reservationsUrl"));
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (this.timeout.compareTo(Duration.ofMillis(1)) < 0
                || this.timeout.compareTo(Duration.ofSeconds(3)) > 0) {
            throw new IllegalArgumentException("timeout must be between 1 ms and 3000 ms (AGENTS.md 6.4)");
        }
        this.tokenIssuer = Objects.requireNonNull(tokenIssuer, "tokenIssuer");
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
        this.json = Objects.requireNonNull(json, "json");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    @Override
    public CallOutcome expireBatch(UUID batchCorrelationId, BatchSize maxBatchSize) {
        String requestBody = serializeRequest(maxBatchSize);
        int maxAttempts = retryPolicy.maxAttempts();
        String lastReason = "no attempts executed";
        Throwable lastCause = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            HttpResponse<String> response;
            try {
                response = send(requestBody, batchCorrelationId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                String reason = "interrupted while calling reservations";
                log.atError()
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("reason", reason)
                        .log("Reservations expiration call interrupted");
                return new CallOutcome.Failed(attempt, reason, e);
            } catch (IOException e) {
                lastCause = e;
                lastReason = describeException(e);
                if (attempt < maxAttempts) {
                    if (!waitBeforeRetry(attempt, maxAttempts, lastReason)) {
                        return new CallOutcome.Failed(attempt, "interrupted while waiting to retry", null);
                    }
                    continue;
                }
                return new CallOutcome.Failed(
                        attempt,
                        "reservations unavailable after " + attempt + " attempts: " + lastReason,
                        lastCause);
            } catch (RuntimeException e) {
                String reason = "unexpected failure calling reservations: " + describeException(e);
                log.atError()
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("error", e.getClass().getSimpleName())
                        .addKeyValue("reason", reason)
                        .setCause(e)
                        .log("Reservations expiration call failed unexpectedly");
                return new CallOutcome.Failed(attempt, reason, e);
            }

            int status = response.statusCode();
            if (status == 200) {
                return parseSuccessResponse(response.body(), attempt);
            }

            if (isTransientStatus(status)) {
                lastCause = null;
                lastReason = describeHttpFailure(status, response.body());
                if (attempt < maxAttempts) {
                    if (!waitBeforeRetry(attempt, maxAttempts, lastReason)) {
                        return new CallOutcome.Failed(attempt, "interrupted while waiting to retry", null);
                    }
                    continue;
                }
                return new CallOutcome.Failed(
                        attempt,
                        "reservations unavailable after " + attempt + " attempts: " + lastReason,
                        null);
            }

            if (status == 401 || status == 403) {
                String reason = "reservations refused service token (HTTP " + status + ")";
                log.atError()
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("status", status)
                        .addKeyValue("reason", reason)
                        .log("Reservations service rejected authentication or authorization");
                return new CallOutcome.Failed(attempt, reason, null);
            }

            String reason = "reservations rejected expiration request (" + describeHttpFailure(status, response.body()) + ")";
            log.atError()
                    .addKeyValue("attempt", attempt)
                    .addKeyValue("status", status)
                    .addKeyValue("reason", reason)
                    .log("Reservations service returned non-retryable error");
            return new CallOutcome.Failed(attempt, reason, null);
        }

        return new CallOutcome.Failed(maxAttempts, lastReason, lastCause);
    }

    URI expirationsUri() {
        return expirationsUri;
    }

    static URI resolveExpirationsUri(URI baseUrl) {
        String raw = baseUrl.toString();
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return URI.create(raw + EXPIRATIONS_PATH);
    }

    private HttpResponse<String> send(String requestBody, UUID batchCorrelationId)
            throws IOException, InterruptedException {
        String authorization = tokenIssuer.issue();
        HttpRequest request = HttpRequest.newBuilder(expirationsUri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", authorization)
                .header("X-Correlation-Id", batchCorrelationId.toString())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        CompletableFuture<HttpResponse<String>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        CompletableFuture<HttpResponse<String>> bounded =
                future.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            return bounded.get();
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof TimeoutException) {
                future.cancel(true);
                throw new HttpTimeoutException("request timed out after " + timeout.toMillis() + " ms");
            }
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new RuntimeException("Unexpected error during async HTTP request", cause);
        }
    }

    private CallOutcome parseSuccessResponse(String body, int attempt) {
        if (body == null || body.isBlank()) {
            String reason = "invalid response body from reservations: empty body";
            log.atError()
                    .addKeyValue("attempt", attempt)
                    .addKeyValue("reason", reason)
                    .log("Reservations service returned invalid 200 payload");
            return new CallOutcome.Failed(attempt, reason, null);
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return invalidBody(attempt, "expected JSON object", null);
            }

            JsonNode expiredCountNode = root.get("expiredCount");
            if (expiredCountNode == null || !expiredCountNode.isIntegralNumber() || !expiredCountNode.canConvertToInt()) {
                return invalidBody(attempt, "missing or invalid integer field expiredCount", null);
            }
            int expiredCount = expiredCountNode.intValue();
            if (expiredCount < 0) {
                return invalidBody(attempt, "expiredCount must be >= 0", null);
            }

            JsonNode reservationIdsNode = root.get("reservationIds");
            if (reservationIdsNode == null || !reservationIdsNode.isArray()) {
                return invalidBody(attempt, "missing or invalid array field reservationIds", null);
            }
            List<String> reservationIds = new ArrayList<>(reservationIdsNode.size());
            for (JsonNode element : reservationIdsNode) {
                if (element == null || !element.isTextual() || element.asText().isBlank()) {
                    return invalidBody(attempt, "reservationIds must contain non-blank strings", null);
                }
                reservationIds.add(element.asText());
            }

            JsonNode hasMoreNode = root.get("hasMore");
            if (hasMoreNode == null || !hasMoreNode.isBoolean()) {
                return invalidBody(attempt, "missing or invalid boolean field hasMore", null);
            }
            boolean hasMore = hasMoreNode.booleanValue();

            JsonNode processedAtNode = root.get("processedAt");
            if (processedAtNode == null || !processedAtNode.isTextual() || processedAtNode.asText().isBlank()) {
                return invalidBody(attempt, "missing or invalid timestamp field processedAt", null);
            }
            Instant processedAt = Instant.parse(processedAtNode.asText());

            return new CallOutcome.Succeeded(
                    new ExpirationBatch(expiredCount, reservationIds, hasMore, processedAt),
                    attempt);
        } catch (JsonProcessingException | DateTimeParseException | IllegalArgumentException e) {
            return invalidBody(attempt, describeException(e), e);
        }
    }

    private CallOutcome.Failed invalidBody(int attempt, String detail, Throwable cause) {
        String reason = "invalid response body from reservations: " + detail;
        log.atError()
                .addKeyValue("attempt", attempt)
                .addKeyValue("reason", reason)
                .log("Reservations service returned invalid 200 payload");
        return new CallOutcome.Failed(attempt, reason, cause);
    }

    private boolean waitBeforeRetry(int attempt, int maxAttempts, String reason) {
        Duration wait = retryPolicy.delayAfter(attempt);
        log.atWarn()
                .addKeyValue("attempt", attempt)
                .addKeyValue("maxAttempts", maxAttempts)
                .addKeyValue("waitMs", wait.toMillis())
                .addKeyValue("reason", reason)
                .log("Reservations expiration call failed, retrying");
        sleeper.accept(wait);
        if (Thread.currentThread().isInterrupted()) {
            log.atError()
                    .addKeyValue("attempt", attempt)
                    .log("Retry backoff interrupted");
            return false;
        }
        return true;
    }

    private String serializeRequest(BatchSize maxBatchSize) {
        try {
            return json.writeValueAsString(Map.of("maxBatchSize", maxBatchSize.value()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize ExpireReservationsRequest", e);
        }
    }

    private String describeHttpFailure(int status, String body) {
        String problemType = extractProblemType(body);
        if (problemType.isEmpty()) {
            return "HTTP " + status;
        }
        return "HTTP " + status + " " + problemType;
    }

    private String extractProblemType(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode node = json.readTree(body);
            return node != null ? node.path("type").asText("") : "";
        } catch (IOException e) {
            return "";
        }
    }

    static boolean isTransientStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static String describeException(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return error.getClass().getSimpleName() + ": " + message;
    }

    private static void sleep(Duration duration) {
        if (duration.isZero() || duration.isNegative()) {
            return;
        }
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
