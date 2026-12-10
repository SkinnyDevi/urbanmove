package com.urbanmove.reservations.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Servidor HTTP local que imita a `availability`: responde estados configurables, simula caídas y registra cabeceras. */
public final class FakeAvailability implements AutoCloseable {

    /** Registro de una petición recibida en `GET /availability/vehicles/{vehicleId}`. */
    public record LookupCall(String path, String authorization, String correlationId) {
    }

    /** Estado configurable de un vehículo en el servidor falso. */
    public record VehicleRecord(String vehicleType, String zoneId, String status) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final Map<String, VehicleRecord> vehicles = new ConcurrentHashMap<>();
    private final List<LookupCall> lookups = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean down;

    public FakeAvailability() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (down) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            if ("/health".equals(path)) {
                byte[] ok = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, ok.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(ok);
                }
                return;
            }
            lookups.add(new LookupCall(
                    path,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("X-Correlation-Id")));
            String vehicleId = path.substring(path.lastIndexOf('/') + 1);
            VehicleRecord record = vehicles.get(vehicleId);
            if (record == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("vehicleId", vehicleId);
            body.put("vehicleType", record.vehicleType());
            body.put("zoneId", record.zoneId());
            body.put("status", record.status());
            body.put("reservable", "AVAILABLE".equals(record.status()));
            body.put("updatedAt", "2026-11-15T09:00:00.000Z");
            byte[] bytes = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public void putVehicle(String vehicleId, String vehicleType, String zoneId, String status) {
        vehicles.put(vehicleId, new VehicleRecord(vehicleType, zoneId, status));
    }

    public void removeVehicle(String vehicleId) {
        vehicles.remove(vehicleId);
    }

    public void down(boolean value) {
        this.down = value;
    }

    public List<LookupCall> lookups() {
        return List.copyOf(lookups);
    }

    public void clearLookups() {
        lookups.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
