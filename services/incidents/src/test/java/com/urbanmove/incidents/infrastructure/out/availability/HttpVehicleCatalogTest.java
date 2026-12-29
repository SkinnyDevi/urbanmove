package com.urbanmove.incidents.infrastructure.out.availability;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.VEHICLE;
import static com.urbanmove.incidents.contract.ServiceContract.AVAILABILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.http.ReceivedRequest;
import com.urbanmove.incidents.http.StubReply;
import com.urbanmove.incidents.http.StubServer;
import com.urbanmove.incidents.infrastructure.http.RequestContext;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Significado de cada respuesta de `availability` y llamadas que provoca. */
class HttpVehicleCatalogTest {

    private static final String PATH = "/availability/vehicles/{vehicleId}";
    private static final VehicleLookup FOUND = new VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());
    private static final VehicleLookup UNAVAILABLE = new VehicleLookup.Unavailable();
    private static final StubReply OVERLOADED = StubReply.of(429, "");

    private final Queue<StubReply> replies = new ConcurrentLinkedQueue<>();
    private final List<Long> longestPauses = new ArrayList<>();

    @AutoClose
    private final StubServer server = new StubServer(request -> replies.remove());

    @ParameterizedTest
    @ValueSource(strings = {"AVAILABLE", "RESERVED", "IN_USE", "LOW_BATTERY", "WITHDRAWN", "RETIRED"})
    void aVehicleIsFoundInAnyStatus(String status) {
        assertEquals(FOUND, find(vehicle(status)));
        assertEquals(1, server.requests().size());
    }

    @Test
    void theRequestFollowsTheContractWithTheIdentityOfTheUser() {
        find(vehicle("AVAILABLE"));
        ReceivedRequest request = server.requests().getFirst();
        AVAILABILITY.assertAccepts(request);
        assertEquals("GET /availability/vehicles/veh-0042", request.method() + " " + request.uri());
        assertEquals(List.of("Bearer user-token"), request.header("Authorization"));
        assertEquals(List.of(CORRELATION_ID.toString()), request.header("X-Correlation-Id"));
    }

    @Test
    void anUnknownVehicleIsNotFoundAtOnce() {
        StubReply unknown = AVAILABILITY.reply("GET", PATH, 404, """
                {"type": "/problems/not-found", "title": "Not found", "status": 404,
                 "correlationId": "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01"}
                """);
        assertEquals(new VehicleLookup.NotFound(), find(unknown));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "<html></html>", "[]", "{}",
        "{\"vehicleType\": \"SCOOTER\"}",
        "{\"zoneId\": \"tafira\"}",
        "{\"vehicleType\": \"scooter\", \"zoneId\": \"tafira\"}",
        "{\"vehicleType\": \"SCOOTER\", \"zoneId\": \"NOT VALID\"}"
    })
    void anUnreadableVehicleIsUnavailableAtOnce(String body) {
        assertEquals(UNAVAILABLE, find(StubReply.of(200, body)));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 204, 302, 400, 401, 403, 407, 409, 410, 428, 430, 499})
    void anyOtherReplyIsUnavailableAtOnce(int status) {
        assertEquals(UNAVAILABLE, find(StubReply.of(status, "")));
        assertEquals(1, server.requests().size());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503, 504, 599})
    void aTransientFailureIsUnavailableAfterThreeCalls(int status) {
        StubReply failure = StubReply.of(status, "");
        assertEquals(UNAVAILABLE, find(failure, failure, failure, vehicle("AVAILABLE")));
        assertEquals(3, server.requests().size());
        assertEquals(List.of(100L, 200L), longestPauses);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void theVehicleIsFoundIfAFailureClears(int failures) {
        for (int failure = 1; failure <= failures; failure++) {
            replies.add(OVERLOADED);
        }
        assertEquals(FOUND, find(vehicle("IN_USE")));
        assertEquals(failures + 1, server.requests().size());
        assertEquals(1, server.requests().stream().map(ReceivedRequest::headers).distinct().count());
    }

    private VehicleLookup find(StubReply... prepared) {
        replies.addAll(List.of(prepared));
        LookupRetries retries = new LookupRetries(3, Duration.ofMillis(100), Duration.ofSeconds(5), longest -> {
            longestPauses.add(longest);
            return 0;
        });
        Supplier<RequestContext> user = () -> new RequestContext("Bearer user-token", CORRELATION_ID);
        return new HttpVehicleCatalog(new TimedHttpClient(TimedHttpClient.MAX_TIMEOUT), server.url(), retries, user)
                .find(VEHICLE.vehicleId());
    }

    private static StubReply vehicle(String status) {
        return AVAILABILITY.reply("GET", PATH, 200, """
                {"vehicleId": "veh-0042", "vehicleType": "SCOOTER", "zoneId": "tafira", "status": "%s",
                 "reservable": false, "updatedAt": "2026-11-15T10:29:00Z"}
                """.formatted(status));
    }
}
