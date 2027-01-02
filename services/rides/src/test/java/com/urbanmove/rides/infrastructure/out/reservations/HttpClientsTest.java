package com.urbanmove.rides.infrastructure.out.reservations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import com.urbanmove.rides.architecture.ports.out.zones.ZonesCatalog;
import com.urbanmove.rides.infrastructure.http.client.HttpClientSettings;
import com.urbanmove.rides.infrastructure.http.context.RequestContext;
import com.urbanmove.rides.infrastructure.out.availability.HttpAvailabilityCatalog;
import com.urbanmove.rides.infrastructure.out.zones.HttpZonesCatalog;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Pruebas de los clientes HTTP hacia `reservations`, `availability` y `zones` (headers, reintentos y 503). */
final class HttpClientsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Test
    void forwardsJwtAndCorrelationIdAndRetriesOnlyTransientErrors() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> seenAuth = new AtomicReference<>();
        AtomicReference<String> seenCorr = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/reservations/vehicles/veh-0042/hold", ex -> {
            seenAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            seenCorr.set(ex.getRequestHeaders().getFirst("X-Correlation-Id"));
            int n = calls.incrementAndGet();
            if (n < 3) {
                ex.sendResponseHeaders(503, -1);
                ex.close();
                return;
            }
            byte[] body = "{\"held\":true,\"heldByRequester\":true,\"reservationId\":\"res-0123\"}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/reservations/res-403", ex -> {
            calls.incrementAndGet();
            ex.sendResponseHeaders(403, -1);
            ex.close();
        });
        server.createContext("/availability/vehicles/veh-0042", ex -> {
            byte[] body = "{\"vehicleId\":\"veh-0042\",\"vehicleType\":\"SCOOTER\",\"zoneId\":\"tafira\",\"status\":\"RESERVED\"}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/zones/unknown", ex -> {
            calls.incrementAndGet();
            ex.sendResponseHeaders(404, -1);
            ex.close();
        });
        server.createContext("/zones/broken", ex -> {
            calls.incrementAndGet();
            ex.sendResponseHeaders(503, -1);
            ex.close();
        });
        server.start();

        try {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            RequestContext ctx = new RequestContext("Bearer test-jwt", "11111111-1111-4111-8111-111111111111");

            HttpReservationsCatalog resClient = new HttpReservationsCatalog(
                    new HttpClientSettings(HTTP, Duration.ofSeconds(3), Duration.ofMillis(1), () -> ctx),
                    JSON, base);
            var hold = assertInstanceOf(
                    ReservationsCatalog.VehicleHoldLookupResult.HeldByRequester.class,
                    resClient.getVehicleHold(new VehicleId("veh-0042")));
            assertEquals(new ReservationId("res-0123"), hold.reservationId());
            assertEquals(3, calls.get());
            assertEquals("Bearer test-jwt", seenAuth.get());
            assertEquals("11111111-1111-4111-8111-111111111111", seenCorr.get());

            // 403 no se reintenta
            calls.set(0);
            assertInstanceOf(
                    ReservationsCatalog.ReservationLookupResult.Forbidden.class,
                    resClient.getReservation(new ReservationId("res-403")));
            assertEquals(1, calls.get());

            // Availability devuelve RESERVED como Usable
            HttpAvailabilityCatalog avClient = new HttpAvailabilityCatalog(
                    new HttpClientSettings(HTTP, Duration.ofSeconds(3), Duration.ofMillis(1), () -> ctx),
                    JSON, base);
            var usable = assertInstanceOf(
                    AvailabilityCatalog.VehicleCheckResult.Usable.class,
                    avClient.checkVehicle(new VehicleId("veh-0042")));
            assertEquals(VehicleState.RESERVED, usable.state());
            assertEquals(VehicleType.SCOOTER, usable.vehicleType());
            assertEquals(new ZoneId("tafira"), usable.zoneId());

            // Zones: 404 sin reintentos; 503 agota los 3 intentos y devuelve Unavailable
            HttpZonesCatalog zonesClient = new HttpZonesCatalog(
                    new HttpClientSettings(HTTP, Duration.ofSeconds(3), Duration.ofMillis(1), () -> ctx),
                    base);
            calls.set(0);
            assertInstanceOf(ZonesCatalog.ZoneLookupResult.NotFound.class, zonesClient.checkZone(new ZoneId("unknown")));
            assertEquals(1, calls.get());

            calls.set(0);
            assertInstanceOf(ZonesCatalog.ZoneLookupResult.Unavailable.class, zonesClient.checkZone(new ZoneId("broken")));
            assertEquals(3, calls.get());
        } finally {
            server.stop(0);
        }
    }
}
