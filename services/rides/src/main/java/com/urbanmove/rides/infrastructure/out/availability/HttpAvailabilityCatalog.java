package com.urbanmove.rides.infrastructure.out.availability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.ParseResult;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.infrastructure.http.HttpDependencyClient;
import com.urbanmove.rides.infrastructure.http.RequestContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP del puerto AvailabilityCatalog (`GET /availability/vehicles/{id}`). */
public final class HttpAvailabilityCatalog implements AvailabilityCatalog {

    private static final Logger log = LoggerFactory.getLogger(HttpAvailabilityCatalog.class);

    private final HttpDependencyClient client;
    private final ObjectMapper json;

    public HttpAvailabilityCatalog(
            HttpClient http,
            ObjectMapper json,
            URI availabilityUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this.client = new HttpDependencyClient(
                "availability", http, availabilityUrl, timeout, baseDelay, requestContextSupplier);
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public VehicleCheckResult checkVehicle(VehicleId vehicleId) {
        return switch (client.get("/availability/vehicles/" + vehicleId.value())) {
            case HttpDependencyClient.Result.Unavailable ignored -> new VehicleCheckResult.Unavailable();
            case HttpDependencyClient.Result.Received(int status, String body) -> {
                if (status == 200) {
                    yield parseBody(vehicleId, body);
                }
                if (status == 404) {
                    yield new VehicleCheckResult.NotFound();
                }
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .addKeyValue("status", status)
                        .log("Availability returned unexpected non-retryable status");
                yield new VehicleCheckResult.Unavailable();
            }
        };
    }

    private VehicleCheckResult parseBody(VehicleId vehicleId, String body) {
        if (body == null || body.isBlank()) {
            log.atWarn().addKeyValue("vehicleId", vehicleId.value()).log("Availability returned empty 200 body");
            return new VehicleCheckResult.Unavailable();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return new VehicleCheckResult.Unavailable();
            }
            ParseResult<VehicleState> parsedState = VehicleState.parse(textOrNull(root, "status"));
            if (!(parsedState instanceof ParseResult.Valid<VehicleState>(VehicleState state))) {
                log.atWarn().addKeyValue("vehicleId", vehicleId.value()).log("Availability returned invalid status");
                return new VehicleCheckResult.Unavailable();
            }
            if (state != VehicleState.AVAILABLE && state != VehicleState.RESERVED) {
                return new VehicleCheckResult.NotAvailable(state);
            }
            ParseResult<VehicleType> parsedType = VehicleType.parse(textOrNull(root, "vehicleType"));
            ParseResult<ZoneId> parsedZone = ZoneId.parse(textOrNull(root, "zoneId"));
            if (!(parsedType instanceof ParseResult.Valid<VehicleType>(VehicleType type))
                    || !(parsedZone instanceof ParseResult.Valid<ZoneId>(ZoneId zoneId))) {
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .log("Availability returned invalid vehicleType or zoneId");
                return new VehicleCheckResult.Unavailable();
            }
            return new VehicleCheckResult.Usable(state, type, zoneId);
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
}
