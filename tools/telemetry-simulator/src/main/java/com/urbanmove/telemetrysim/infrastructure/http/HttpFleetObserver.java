package com.urbanmove.telemetrysim.infrastructure.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetrysim.application.port.FleetObserver;
import com.urbanmove.telemetrysim.domain.Location;
import com.urbanmove.telemetrysim.domain.ObservedVehicle;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Lee de GET /telemetry/vehicles, zona a zona y página a página, lo que telemetry sabe de cada vehículo. */
public final class HttpFleetObserver implements FleetObserver {
    private final HttpCaller http;
    private final URI telemetryUrl;
    private final ObjectMapper json;

    public HttpFleetObserver(HttpCaller http, URI telemetryUrl, ObjectMapper json) {
        this.http = Objects.requireNonNull(http);
        this.telemetryUrl = Objects.requireNonNull(telemetryUrl);
        this.json = Objects.requireNonNull(json);
    }

    @Override
    public Map<String, ObservedVehicle> observe(Set<String> zoneIds) {
        Map<String, ObservedVehicle> vehicles = new HashMap<>();
        for (String zone : zoneIds) {
            String cursor = null;
            do {
                String query = "/telemetry/vehicles?limit=200&zoneId=" + zone
                        + (cursor == null ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
                JsonNode page = parse(http.get(telemetryUrl.resolve(query)));
                for (JsonNode item : page.path("items")) {
                    ObservedVehicle vehicle = vehicle(item);
                    vehicles.put(vehicle.vehicleId(), vehicle);
                }
                cursor = page.path("nextCursor").isTextual() ? page.path("nextCursor").asText() : null;
            } while (cursor != null);
        }
        return vehicles;
    }

    private static ObservedVehicle vehicle(JsonNode item) {
        JsonNode location = item.get("location");
        return new ObservedVehicle(item.path("vehicleId").asText(), item.path("zoneId").asText(),
                item.path("batteryLevel").isInt() ? item.get("batteryLevel").asInt() : null,
                location == null ? null : new Location(location.path("lat").asDouble(), location.path("lon").asDouble()),
                item.path("odometerKm").asDouble(), instant(item, "lastReadingAt"), instant(item, "lastServiceAt"));
    }

    private static Instant instant(JsonNode item, String field) {
        JsonNode value = item.get(field);
        return value != null && value.isTextual() ? Instant.parse(value.asText()) : null;
    }

    private JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("telemetry answered something that is not JSON", e);
        }
    }
}
