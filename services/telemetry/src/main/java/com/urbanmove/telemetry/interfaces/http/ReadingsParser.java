package com.urbanmove.telemetry.interfaces.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetry.domain.Location;
import com.urbanmove.telemetry.domain.Reading;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.interfaces.http.ApiProblem.FieldError;
import io.javalin.http.Context;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Lee y valida el cuerpo de POST /telemetry/readings según telemetry.yaml. */
final class ReadingsParser {
    static final int MAX_READINGS = 100;
    private static final Set<String> FIELDS = Set.of("vehicleId", "recordedAt", "batteryLevel", "location", "odometerKm");

    private final ObjectMapper json;

    ReadingsParser(ObjectMapper json) {
        this.json = Objects.requireNonNull(json);
    }

    List<Reading> parse(Context ctx) {
        JsonNode root;
        try {
            root = json.readTree(ctx.bodyAsBytes());
        } catch (IOException e) {
            throw ApiProblem.validation("body", "must be valid JSON");
        }
        if (root == null || !root.isObject() || root.size() != 1 || !root.path("readings").isArray()) {
            throw ApiProblem.validation("readings", "the body must be {\"readings\": [...]}");
        }
        JsonNode readings = root.get("readings");
        if (readings.isEmpty() || readings.size() > MAX_READINGS) {
            throw ApiProblem.validation("readings", "must have between 1 and " + MAX_READINGS + " readings");
        }
        List<FieldError> errors = new ArrayList<>();
        List<Reading> parsed = new ArrayList<>();
        for (int i = 0; i < readings.size(); i++) {
            try {
                parsed.add(reading(readings.get(i)));
            } catch (IllegalArgumentException | NullPointerException e) {
                errors.add(new FieldError("readings[" + i + "]", e.getMessage() == null ? "is not valid" : e.getMessage()));
            }
        }
        if (!errors.isEmpty()) {
            throw ApiProblem.validation(errors);
        }
        return parsed;
    }

    private static Reading reading(JsonNode node) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("must be an object");
        }
        node.fieldNames().forEachRemaining(name -> {
            if (!FIELDS.contains(name)) {
                throw new IllegalArgumentException("unknown field " + name);
            }
        });
        JsonNode location = node.path("location");
        if (!location.path("lat").isNumber() || !location.path("lon").isNumber() || location.size() != 2) {
            throw new IllegalArgumentException("location must be {lat, lon}");
        }
        if (!node.path("batteryLevel").isIntegralNumber() || !node.path("odometerKm").isNumber()) {
            throw new IllegalArgumentException("batteryLevel must be an integer and odometerKm a number");
        }
        return new Reading(new VehicleId(node.path("vehicleId").asText()),
                Instant.parse(node.path("recordedAt").asText()),
                node.get("batteryLevel").asInt(),
                new Location(location.get("lat").asDouble(), location.get("lon").asDouble()),
                node.get("odometerKm").asDouble());
    }
}
