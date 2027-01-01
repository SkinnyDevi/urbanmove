package com.urbanmove.reservations.infrastructure.out.availability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.ParseResult;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.reservations.infrastructure.http.client.HttpDependencyClient;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP del puerto AvailabilityCatalog (`GET /availability/vehicles/{id}`). */
public final class HttpAvailabilityCatalog implements AvailabilityCatalog {

    public static final Duration DEFAULT_TOTAL_DEADLINE = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(HttpAvailabilityCatalog.class);

    private final HttpDependencyClient client;
    private final ObjectMapper json;

    public HttpAvailabilityCatalog(HttpClientSettings settings, ObjectMapper json, URI baseUri) {
        this(settings, json, baseUri, DEFAULT_TOTAL_DEADLINE, Clock.systemUTC());
    }

    public HttpAvailabilityCatalog(
            HttpClientSettings settings, ObjectMapper json, URI baseUri, Duration totalDeadline, Clock clock) {
        this.client = new HttpDependencyClient(log, "Availability", baseUri, settings, totalDeadline, clock);
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public VehicleCheckResult checkVehicle(VehicleId vehicleId) {
        String path = "/availability/vehicles/" + vehicleId.value();
        return switch (client.get(path, "vehicleId", vehicleId.value())) {
            case HttpDependencyClient.Result.Unavailable _ -> new VehicleCheckResult.Unavailable();
            case HttpDependencyClient.Result.Received(int status, String body) -> answer(vehicleId, status, body);
        };
    }

    private VehicleCheckResult answer(VehicleId vehicleId, int status, String body) {
        if (status == 200) {
            return parseBody(vehicleId, body);
        }
        if (status == 404) {
            return new VehicleCheckResult.NotFound();
        }
        log.atWarn()
                .addKeyValue("vehicleId", vehicleId.value())
                .addKeyValue("status", status)
                .log("Availability check failed with non-retryable status");
        return new VehicleCheckResult.Unavailable();
    }

    private VehicleCheckResult parseBody(VehicleId vehicleId, String body) {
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
            return vehicleOf(vehicleId, root);
        } catch (IOException e) {
            log.atWarn()
                    .addKeyValue("vehicleId", vehicleId.value())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Failed to parse availability response");
            return new VehicleCheckResult.Unavailable();
        }
    }

    private static VehicleCheckResult vehicleOf(VehicleId vehicleId, JsonNode root) {
        String rawStatus = textOrNull(root, "status");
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
        return available(vehicleId, root);
    }

    private static VehicleCheckResult available(VehicleId vehicleId, JsonNode root) {
        ParseResult<VehicleType> parsedType = VehicleType.parse(textOrNull(root, "vehicleType"));
        ParseResult<ZoneId> parsedZone = ZoneId.parse(textOrNull(root, "zoneId"));
        if (!(parsedType instanceof ParseResult.Valid<VehicleType>(VehicleType vehicleType))
                || !(parsedZone instanceof ParseResult.Valid<ZoneId>(ZoneId zoneId))) {
            log.atWarn()
                    .addKeyValue("vehicleId", vehicleId.value())
                    .log("Availability returned invalid vehicleType or zoneId");
            return new VehicleCheckResult.Unavailable();
        }
        return new VehicleCheckResult.Available(vehicleType, zoneId);
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
