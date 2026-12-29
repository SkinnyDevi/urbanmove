package com.urbanmove.reservations.infrastructure.out.availability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.http.RequestContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Adaptador HTTP del puerto AvailabilityCatalog con timeout por intento (≤ 3 s),
 * plazo total acotado (defecto 5 s) y reintentos con backoff exponencial y jitter.
 */
public final class HttpAvailabilityCatalog implements AvailabilityCatalog {

    public static final Duration DEFAULT_TOTAL_DEADLINE = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(HttpAvailabilityCatalog.class);
    private static final int MAX_ATTEMPTS = 3;

    private final HttpClient http;
    private final ObjectMapper json;
    private final String normalizedBaseUrl;
    private final Duration timeout;
    private final Duration baseDelay;
    private final Duration totalDeadline;
    private final Clock clock;
    private final Supplier<RequestContext> requestContextSupplier;

    public HttpAvailabilityCatalog(
            HttpClient http,
            ObjectMapper json,
            URI availabilityUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this(
                http,
                json,
                availabilityUrl,
                timeout,
                baseDelay,
                DEFAULT_TOTAL_DEADLINE,
                Clock.systemUTC(),
                requestContextSupplier);
    }

    public HttpAvailabilityCatalog(
            HttpClient http,
            ObjectMapper json,
            URI availabilityUrl,
            Duration timeout,
            Duration baseDelay,
            Duration totalDeadline,
            Clock clock,
            Supplier<RequestContext> requestContextSupplier) {
        this.http = Objects.requireNonNull(http, "http");
        this.json = Objects.requireNonNull(json, "json");
        this.normalizedBaseUrl =
                stripTrailingSlashes(Objects.requireNonNull(availabilityUrl, "availabilityUrl").toString());
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.baseDelay = Objects.requireNonNull(baseDelay, "baseDelay");
        this.totalDeadline = Objects.requireNonNull(totalDeadline, "totalDeadline");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.requestContextSupplier = Objects.requireNonNull(requestContextSupplier, "requestContextSupplier");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (baseDelay.isNegative()) {
            throw new IllegalArgumentException("baseDelay must be >= 0");
        }
        if (totalDeadline.isNegative() || totalDeadline.isZero()) {
            throw new IllegalArgumentException("totalDeadline must be positive");
        }
    }

    @Override
    public VehicleCheckResult checkVehicle(VehicleId vehicleId) {
        URI targetUri = URI.create(normalizedBaseUrl + "/availability/vehicles/" + vehicleId.value());
        RequestContext context = requestContextSupplier.get();
        Instant deadline = clock.instant().plus(totalDeadline);

        String lastProblem = "unknown";
        int executedAttempts = 0;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                lastProblem = "total deadline exceeded";
                break;
            }
            Duration attemptTimeout = remaining.compareTo(timeout) < 0 ? remaining : timeout;
            HttpRequest request = buildRequest(targetUri, attemptTimeout, context);
            executedAttempts++;
            try {
                HttpResponse<String> response = sendWithTimeout(request, attemptTimeout);
                int status = response.statusCode();
                if (status == 200) {
                    return parseAvailabilityBody(vehicleId, response.body());
                }
                if (status == 404) {
                    return new VehicleCheckResult.NotFound();
                }
                lastProblem = "HTTP " + status;
                if (status < 500 && status != 429) {
                    log.atWarn()
                            .addKeyValue("vehicleId", vehicleId.value())
                            .addKeyValue("status", status)
                            .log("Availability check failed with non-retryable status");
                    return new VehicleCheckResult.Unavailable();
                }
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("status", status)
                        .log("Availability check returned transient error");
            } catch (IOException e) {
                lastProblem = e.getClass().getSimpleName();
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .addKeyValue("attempt", attempt)
                        .addKeyValue("error", lastProblem)
                        .addKeyValue("reason", e.getMessage())
                        .log("Availability check failed due to I/O error");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .log("Availability check interrupted");
                return new VehicleCheckResult.Unavailable();
            }
            if (attempt < MAX_ATTEMPTS && !pause(attempt, deadline)) {
                lastProblem = "total deadline exceeded";
                break;
            }
        }
        log.atWarn()
                .addKeyValue("vehicleId", vehicleId.value())
                .addKeyValue("attempts", executedAttempts)
                .addKeyValue("reason", lastProblem)
                .log("Availability service unavailable after retries");
        return new VehicleCheckResult.Unavailable();
    }

    private HttpResponse<String> sendWithTimeout(HttpRequest request, Duration attemptTimeout)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return future.get(attemptTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            // Solo cancelar un intercambio aún pendiente cierra la conexión (orTimeout lo daría por completado).
            future.cancel(true);
            throw new HttpTimeoutException("request timed out after " + attemptTimeout.toMillis() + " ms");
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

    private static HttpRequest buildRequest(URI targetUri, Duration requestTimeout, RequestContext context) {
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

    private VehicleCheckResult parseAvailabilityBody(VehicleId vehicleId, String body) {
        if (body == null || body.isBlank()) {
            log.atWarn().addKeyValue("vehicleId", vehicleId.value()).log("Availability returned empty 200 body");
            return new VehicleCheckResult.Unavailable();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                log.atWarn().addKeyValue("vehicleId", vehicleId.value()).log("Availability body is not a JSON object");
                return new VehicleCheckResult.Unavailable();
            }
            String rawStatus = textOrNull(root, "status");
            String rawType = textOrNull(root, "vehicleType");
            String rawZone = textOrNull(root, "zoneId");

            ParseResult<VehicleState> parsedState = VehicleState.parse(rawStatus);
            if (!(parsedState instanceof ParseResult.Valid<VehicleState>(VehicleState state))) {
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .addKeyValue("status", String.valueOf(rawStatus))
                        .log("Availability returned invalid vehicle state");
                return new VehicleCheckResult.Unavailable();
            }
            if (state != VehicleState.AVAILABLE) {
                return new VehicleCheckResult.NotAvailable(state);
            }
            ParseResult<VehicleType> parsedType = VehicleType.parse(rawType);
            ParseResult<ZoneId> parsedZone = ZoneId.parse(rawZone);
            if (!(parsedType instanceof ParseResult.Valid<VehicleType>(VehicleType vehicleType))
                    || !(parsedZone instanceof ParseResult.Valid<ZoneId>(ZoneId zoneId))) {
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .log("Availability returned invalid vehicleType or zoneId");
                return new VehicleCheckResult.Unavailable();
            }
            return new VehicleCheckResult.Available(vehicleType, zoneId);
        } catch (IOException e) {
            log.atWarn()
                    .addKeyValue("vehicleId", vehicleId.value())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Failed to parse availability response");
            return new VehicleCheckResult.Unavailable();
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private boolean pause(int attempt, Instant deadline) {
        Duration remaining = Duration.between(clock.instant(), deadline);
        if (remaining.isNegative() || remaining.isZero()) {
            return false;
        }
        long maxMs = Math.max(0L, baseDelay.toMillis() << (attempt - 1));
        if (maxMs == 0L) {
            return true;
        }
        long sleepMs = ThreadLocalRandom.current().nextLong(maxMs + 1);
        if (sleepMs >= remaining.toMillis()) {
            return false;
        }
        try {
            Thread.sleep(sleepMs);
            return clock.instant().isBefore(deadline);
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
