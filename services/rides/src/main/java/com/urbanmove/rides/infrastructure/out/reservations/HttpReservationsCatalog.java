package com.urbanmove.rides.infrastructure.out.reservations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.ParseResult;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import com.urbanmove.rides.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.rides.infrastructure.http.client.HttpDependencyClient;
import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP del puerto ReservationsCatalog (`GET /reservations/{id}` y `GET /reservations/vehicles/{id}/hold`). */
public final class HttpReservationsCatalog implements ReservationsCatalog {

    private static final Logger log = LoggerFactory.getLogger(HttpReservationsCatalog.class);
    private static final Set<String> KNOWN_STATUSES = Set.of("ACTIVE", "CANCELLED", "EXPIRED", "CONVERTED");

    private final HttpDependencyClient client;
    private final ObjectMapper json;

    public HttpReservationsCatalog(HttpClientSettings settings, ObjectMapper json, URI reservationsUrl) {
        this.client = new HttpDependencyClient("reservations", reservationsUrl, settings);
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public ReservationLookupResult getReservation(ReservationId reservationId) {
        return switch (client.get("/reservations/" + reservationId.value())) {
            case HttpDependencyClient.Result.Unavailable ignored -> new ReservationLookupResult.Unavailable();
            case HttpDependencyClient.Result.Received(int status, String body) -> {
                if (status == 200) {
                    yield parseReservation(reservationId, body);
                }
                if (status == 404) {
                    yield new ReservationLookupResult.NotFound();
                }
                if (status == 403) {
                    yield new ReservationLookupResult.Forbidden();
                }
                log.atWarn()
                        .addKeyValue("reservationId", reservationId.value())
                        .addKeyValue("status", status)
                        .log("Reservations returned unexpected non-retryable status");
                yield new ReservationLookupResult.Unavailable();
            }
        };
    }

    @Override
    public VehicleHoldLookupResult getVehicleHold(VehicleId vehicleId) {
        return switch (client.get("/reservations/vehicles/" + vehicleId.value() + "/hold")) {
            case HttpDependencyClient.Result.Unavailable ignored -> new VehicleHoldLookupResult.Unavailable();
            case HttpDependencyClient.Result.Received(int status, String body) -> {
                if (status == 200) {
                    yield parseHold(vehicleId, body);
                }
                log.atWarn()
                        .addKeyValue("vehicleId", vehicleId.value())
                        .addKeyValue("status", status)
                        .log("Reservations hold check returned unexpected status");
                yield new VehicleHoldLookupResult.Unavailable();
            }
        };
    }

    private ReservationLookupResult parseReservation(ReservationId requestedId, String body) {
        if (body == null || body.isBlank()) {
            return new ReservationLookupResult.Unavailable();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return new ReservationLookupResult.Unavailable();
            }
            return reservationOf(requestedId, root);
        } catch (IOException e) {
            log.atWarn()
                    .addKeyValue("reservationId", requestedId.value())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Failed to parse reservation response");
            return new ReservationLookupResult.Unavailable();
        }
    }

    private VehicleHoldLookupResult parseHold(VehicleId vehicleId, String body) {
        if (body == null || body.isBlank()) {
            return new VehicleHoldLookupResult.Unavailable();
        }
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()) {
                return new VehicleHoldLookupResult.Unavailable();
            }
            return holdOf(vehicleId, root);
        } catch (IOException e) {
            log.atWarn()
                    .addKeyValue("vehicleId", vehicleId.value())
                    .addKeyValue("error", e.getClass().getSimpleName())
                    .log("Failed to parse vehicle hold response");
            return new VehicleHoldLookupResult.Unavailable();
        }
    }

    private static ReservationLookupResult reservationOf(ReservationId requestedId, JsonNode root) {
        ParseResult<ReservationId> resId = ReservationId.parse(textOrNull(root, "reservationId"));
        ParseResult<UserId> userId = UserId.parse(textOrNull(root, "userId"));
        ParseResult<VehicleId> vehicleId = VehicleId.parse(textOrNull(root, "vehicleId"));
        String status = textOrNull(root, "status");
        if (!(resId instanceof ParseResult.Valid<ReservationId>(var validResId))
                || !(userId instanceof ParseResult.Valid<UserId>(var validUserId))
                || !(vehicleId instanceof ParseResult.Valid<VehicleId>(var validVehicleId))
                || status == null
                || !KNOWN_STATUSES.contains(status)) {
            log.atWarn()
                    .addKeyValue("reservationId", requestedId.value())
                    .log("Reservations returned malformed reservation payload");
            return new ReservationLookupResult.Unavailable();
        }
        return new ReservationLookupResult.Found(validResId, validUserId, validVehicleId, status);
    }

    private static VehicleHoldLookupResult holdOf(VehicleId vehicleId, JsonNode root) {
        JsonNode held = root.get("held");
        JsonNode byRequester = root.get("heldByRequester");
        if (held == null || !held.isBoolean() || byRequester == null || !byRequester.isBoolean()) {
            log.atWarn().addKeyValue("vehicleId", vehicleId.value()).log("Malformed hold response");
            return new VehicleHoldLookupResult.Unavailable();
        }
        if (!held.asBoolean()) {
            return new VehicleHoldLookupResult.Free();
        }
        if (!byRequester.asBoolean()) {
            return new VehicleHoldLookupResult.HeldByAnother();
        }
        return ownHoldOf(vehicleId, root);
    }

    private static VehicleHoldLookupResult ownHoldOf(VehicleId vehicleId, JsonNode root) {
        ParseResult<ReservationId> parsedId = ReservationId.parse(textOrNull(root, "reservationId"));
        if (!(parsedId instanceof ParseResult.Valid<ReservationId>(var validResId))) {
            log.atWarn()
                    .addKeyValue("vehicleId", vehicleId.value())
                    .log("Hold response reported heldByRequester=true without valid reservationId");
            return new VehicleHoldLookupResult.Unavailable();
        }
        return new VehicleHoldLookupResult.HeldByRequester(validResId);
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
