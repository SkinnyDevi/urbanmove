package com.urbanmove.telemetrysim.infrastructure.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetrysim.application.port.TelemetrySink;
import com.urbanmove.telemetrysim.domain.Reading;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Envía las lecturas a POST /telemetry/readings en lotes de 100 y cuenta los resultados. */
public final class HttpTelemetrySink implements TelemetrySink {
    static final int BATCH = 100;

    private final HttpCaller http;
    private final URI readingsUri;
    private final ObjectMapper json;

    public HttpTelemetrySink(HttpCaller http, URI telemetryUrl, ObjectMapper json) {
        this.http = Objects.requireNonNull(http);
        this.readingsUri = telemetryUrl.resolve("/telemetry/readings");
        this.json = Objects.requireNonNull(json);
    }

    @Override
    public Map<String, Integer> send(List<Reading> readings) {
        Map<String, Integer> outcomes = new TreeMap<>();
        for (int from = 0; from < readings.size(); from += BATCH) {
            List<Reading> batch = readings.subList(from, Math.min(readings.size(), from + BATCH));
            try {
                for (JsonNode result : json.readTree(http.post(readingsUri, body(batch))).path("results")) {
                    outcomes.merge(result.path("outcome").asText(), 1, Integer::sum);
                }
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("telemetry answered something that is not JSON", e);
            }
        }
        return outcomes;
    }

    private String body(List<Reading> batch) throws JsonProcessingException {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Reading r : batch) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("vehicleId", r.vehicleId());
            item.put("recordedAt", r.recordedAt().toString());
            item.put("batteryLevel", r.batteryLevel());
            item.put("location", Map.of("lat", r.location().lat(), "lon", r.location().lon()));
            item.put("odometerKm", r.odometerKm());
            items.add(item);
        }
        return json.writeValueAsString(Map.of("readings", items));
    }
}
