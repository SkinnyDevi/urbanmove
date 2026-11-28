package com.urbanmove.telemetrysim.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetrysim.domain.Location;
import com.urbanmove.telemetrysim.domain.SimulatedVehicle;
import com.urbanmove.telemetrysim.domain.VehicleType;
import com.urbanmove.telemetrysim.domain.ZoneArea;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Lee las zonas y la flota (mismo formato que las semillas de los servicios) y coloca cada vehículo. */
public final class SeedFiles {
    private final ObjectMapper json = new ObjectMapper();

    public Map<String, ZoneArea> zones(String location) {
        Map<String, ZoneArea> zones = new LinkedHashMap<>();
        for (JsonNode node : read(location)) {
            JsonNode center = node.path("center");
            zones.put(node.path("zoneId").asText(), new ZoneArea(node.path("zoneId").asText(),
                    new Location(center.path("lat").asDouble(), center.path("lon").asDouble()),
                    node.path("radiusMeters").asDouble()));
        }
        return zones;
    }

    public List<SimulatedVehicle> fleet(String location, Map<String, ZoneArea> zones, RandomGenerator random) {
        List<SimulatedVehicle> fleet = new ArrayList<>();
        for (JsonNode node : read(location)) {
            ZoneArea zone = zones.get(node.path("initialZoneId").asText());
            if (zone == null) {
                throw new IllegalArgumentException("Unknown zone " + node.path("initialZoneId").asText());
            }
            fleet.add(new SimulatedVehicle(node.path("vehicleId").asText(),
                    VehicleType.valueOf(node.path("vehicleType").asText()), zone, zone.randomPoint(random),
                    35 + random.nextDouble() * 65, random.nextDouble() * 2000));
        }
        return fleet;
    }

    private JsonNode read(String location) {
        try (InputStream in = open(location)) {
            JsonNode root = json.readTree(in);
            if (root == null || !root.isArray()) {
                throw new IllegalArgumentException(location + " must be a JSON array");
            }
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + location, e);
        }
    }

    private static InputStream open(String location) throws IOException {
        if (location.startsWith("classpath:")) {
            InputStream in = SeedFiles.class.getClassLoader().getResourceAsStream(location.substring(10));
            if (in == null) {
                throw new IOException("Not found in classpath: " + location);
            }
            return in;
        }
        return Files.newInputStream(Path.of(location));
    }
}
