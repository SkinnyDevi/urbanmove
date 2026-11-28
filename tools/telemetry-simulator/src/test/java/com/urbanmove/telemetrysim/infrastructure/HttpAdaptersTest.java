package com.urbanmove.telemetrysim.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetrysim.domain.Location;
import com.urbanmove.telemetrysim.domain.Reading;
import com.urbanmove.telemetrysim.infrastructure.http.HttpCaller;
import com.urbanmove.telemetrysim.infrastructure.http.HttpFleetObserver;
import com.urbanmove.telemetrysim.infrastructure.http.HttpTelemetrySink;
import com.urbanmove.telemetrysim.infrastructure.http.ServiceToken;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Los adaptadores HTTP contra un telemetry falso: lotes, reintentos, token y lastServiceAt. */
class HttpAdaptersTest {
    static final String SECRET = "test-only-secret-with-at-least-32-bytes!!";
    private final FakeTelemetry telemetry = new FakeTelemetry();
    private final ObjectMapper json = new ObjectMapper();

    static HttpCaller caller() {
        return new HttpCaller(HttpClient.newHttpClient(), Duration.ofSeconds(2),
                new ServiceToken(SECRET, "svc-telemetry-simulator", Clock.systemUTC()), Duration.ofMillis(5));
    }

    static List<Reading> readings(int count) {
        List<Reading> readings = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            readings.add(new Reading("veh-" + i, Instant.parse("2026-11-20T10:00:00Z"), 50,
                    new Location(28.1, -15.4), 10.5));
        }
        return readings;
    }

    @AfterEach
    void stop() {
        telemetry.close();
    }

    @Test
    void readingsAreSentInBatchesOfOneHundred() {
        Map<String, Integer> outcomes = new HttpTelemetrySink(caller(), telemetry.url(), json).send(readings(250));

        assertEquals(3, telemetry.requests().size());
        assertEquals(Map.of("APPLIED", 250), outcomes);
    }

    @Test
    void aTemporaryFailureIsRetried() {
        telemetry.failNext(2);

        new HttpTelemetrySink(caller(), telemetry.url(), json).send(readings(3));

        assertEquals(3, telemetry.requests().size());
    }

    @Test
    void persistentFailuresAreReported() {
        telemetry.failNext(10);

        assertThrows(HttpCaller.CallFailedException.class,
                () -> new HttpTelemetrySink(caller(), telemetry.url(), json).send(readings(3)));
    }

    @Test
    void theTokenIsAValidHs256JwtWithTheAdminRole() throws Exception {
        new HttpTelemetrySink(caller(), telemetry.url(), json).send(readings(1));

        String[] parts = telemetry.requests().get(0).authorization().substring(7).split("\\.");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, parts[2]);
        var claims = json.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertEquals("admin", claims.get("roles").get(0).asText());
        assertTrue(claims.get("exp").asLong() > claims.get("iat").asLong());
    }

    @Test
    void whatTelemetryKnowsIsRead() {
        telemetry.answerVehicles("{\"items\":[{\"vehicleId\":\"veh-1\",\"zoneId\":\"triana\",\"batteryLevel\":12,"
                + "\"location\":{\"lat\":28.1,\"lon\":-15.4},\"odometerKm\":640.5,\"lastReadingAt\":\"2026-11-20T08:00:00Z\","
                + "\"lastServiceAt\":\"2026-11-20T09:00:00Z\"},{\"vehicleId\":\"veh-2\",\"zoneId\":\"triana\","
                + "\"batteryLevel\":null,\"odometerKm\":0,\"lastReadingAt\":null,\"lastServiceAt\":null}],\"nextCursor\":null}");

        var vehicles = new HttpFleetObserver(caller(), telemetry.url(), json).observe(Set.of("triana"));

        assertEquals(12, vehicles.get("veh-1").batteryLevel());
        assertEquals(640.5, vehicles.get("veh-1").odometerKm());
        assertTrue(vehicles.get("veh-1").servicedAfterLastReading());
        assertNull(vehicles.get("veh-2").batteryLevel());
        assertNull(vehicles.get("veh-2").location());
        assertTrue(telemetry.requests().get(0).path().contains("zoneId=triana"));
    }

    @Test
    void theSeedFilesBuildTheWholeFleetInsideTheirZones() {
        SeedFiles seeds = new SeedFiles();
        var zones = seeds.zones("classpath:seed/zones.json");
        var fleet = seeds.fleet("classpath:seed/vehicles.json", zones, new java.util.Random(1));

        assertEquals(8, zones.size());
        assertEquals(100, fleet.size());
        assertTrue(fleet.stream().allMatch(v -> zones.get(v.zoneId()).contains(v.read(Instant.EPOCH).location())));
    }
}
