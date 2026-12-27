package com.urbanmove.rides.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Servidor HTTP local en memoria que simula `reservations`, `availability` y `zones` para tests de integración. */
public final class FakeDependencies {

    public final AtomicInteger reservationsCalls = new AtomicInteger();
    public final AtomicInteger availabilityCalls = new AtomicInteger();
    public final AtomicInteger zonesCalls = new AtomicInteger();

    private final HttpServer server;
    private final Map<String, ReservationStub> reservations = new ConcurrentHashMap<>();
    private final Map<String, HoldStub> holds = new ConcurrentHashMap<>();
    private final Map<String, VehicleStub> vehicles = new ConcurrentHashMap<>();
    private final Set<String> zones = ConcurrentHashMap.newKeySet();
    private volatile boolean reservationsDown;
    private volatile boolean availabilityDown;
    private volatile boolean zonesDown;

    public FakeDependencies() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to bind fake dependencies HTTP server", e);
        }
        server.createContext("/health", ex -> respond(ex, 200, "{\"status\":\"UP\"}"));
        server.createContext("/reservations/", this::handleReservations);
        server.createContext("/availability/vehicles/", this::handleAvailability);
        server.createContext("/zones/", this::handleZones);
        server.start();
    }

    public URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public void reset() {
        reservations.clear();
        holds.clear();
        vehicles.clear();
        zones.clear();
        zones.addAll(Set.of("tafira", "mesa-y-lopez", "las-canteras", "triana"));
        reservationsDown = false;
        availabilityDown = false;
        zonesDown = false;
        resetCounters();
    }

    public void resetCounters() {
        reservationsCalls.set(0);
        availabilityCalls.set(0);
        zonesCalls.set(0);
    }

    public void putReservation(String id, String userId, String vehicleId, String status) {
        reservations.put(id, new ReservationStub(id, userId, vehicleId, status));
    }

    public void putHold(String vehicleId, boolean held, boolean heldByRequester, String reservationId) {
        holds.put(vehicleId, new HoldStub(held, heldByRequester, reservationId));
    }

    public void putVehicle(String vehicleId, String vehicleType, String zoneId, String status) {
        vehicles.put(vehicleId, new VehicleStub(vehicleId, vehicleType, zoneId, status));
    }

    public void setReservationsDown(boolean down) {
        this.reservationsDown = down;
    }

    public void setAvailabilityDown(boolean down) {
        this.availabilityDown = down;
    }

    public void setZonesDown(boolean down) {
        this.zonesDown = down;
    }

    private void handleReservations(HttpExchange ex) throws IOException {
        reservationsCalls.incrementAndGet();
        if (reservationsDown) {
            respond(ex, 503, "{\"status\":503}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        if (path.startsWith("/reservations/vehicles/") && path.endsWith("/hold")) {
            String vehicleId = path.substring("/reservations/vehicles/".length(), path.length() - "/hold".length());
            HoldStub hold = holds.getOrDefault(vehicleId, new HoldStub(false, false, null));
            String resJson = hold.reservationId() == null ? "null" : "\"" + hold.reservationId() + "\"";
            respond(ex, 200, "{\"held\":" + hold.held()
                    + ",\"heldByRequester\":" + hold.heldByRequester()
                    + ",\"reservationId\":" + resJson + ",\"expiresAt\":null}");
            return;
        }
        String resId = path.substring("/reservations/".length());
        ReservationStub stub = reservations.get(resId);
        if (stub == null) {
            respond(ex, 404, "{\"type\":\"/problems/not-found\",\"status\":404}");
            return;
        }
        respond(ex, 200, "{\"reservationId\":\"" + stub.id()
                + "\",\"userId\":\"" + stub.userId()
                + "\",\"vehicleId\":\"" + stub.vehicleId()
                + "\",\"status\":\"" + stub.status() + "\"}");
    }

    private void handleAvailability(HttpExchange ex) throws IOException {
        availabilityCalls.incrementAndGet();
        if (availabilityDown) {
            respond(ex, 503, "{\"status\":503}");
            return;
        }
        String vehicleId = ex.getRequestURI().getPath().substring("/availability/vehicles/".length());
        VehicleStub stub = vehicles.get(vehicleId);
        if (stub == null) {
            respond(ex, 404, "{\"type\":\"/problems/not-found\",\"status\":404}");
            return;
        }
        respond(ex, 200, "{\"vehicleId\":\"" + stub.vehicleId()
                + "\",\"vehicleType\":\"" + stub.vehicleType()
                + "\",\"zoneId\":\"" + stub.zoneId()
                + "\",\"status\":\"" + stub.status() + "\"}");
    }

    private void handleZones(HttpExchange ex) throws IOException {
        zonesCalls.incrementAndGet();
        if (zonesDown) {
            respond(ex, 503, "{\"status\":503}");
            return;
        }
        String zoneId = ex.getRequestURI().getPath().substring("/zones/".length());
        if (!zones.contains(zoneId)) {
            respond(ex, 404, "{\"type\":\"/problems/not-found\",\"status\":404}");
            return;
        }
        respond(ex, 200, "{\"zoneId\":\"" + zoneId + "\",\"name\":\"" + zoneId + "\"}");
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private record ReservationStub(String id, String userId, String vehicleId, String status) {
    }

    private record HoldStub(boolean held, boolean heldByRequester, String reservationId) {
    }

    private record VehicleStub(String vehicleId, String vehicleType, String zoneId, String status) {
    }
}
