package com.urbanmove.rides.contract;

import static com.urbanmove.rides.contract.Contracts.assertEventMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideCompletion;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.model.ride.pricing.Money;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.infrastructure.out.events.EventEnvelopes;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Valida que los envelopes de `RideStarted` y `RideFinished` cumplen los esquemas AsyncAPI oficiales. */
final class EventEnvelopeContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(JSON);
    private static final Instant T0 = Instant.parse("2026-11-15T09:05:00.000Z");

    @Test
    void rideStartedWithAndWithoutReservationMatchesAsyncApiSchema() throws Exception {
        DomainEvent.RideStarted withRes = new DomainEvent.RideStarted(
                new RideDetails(
                    new RideId("ride-0456"),
                    new VehicleId("veh-0042"),
                    VehicleType.SCOOTER,
                    new UserId("usr-0007"),
                    Optional.of(new ReservationId("res-0123")),
                    new ZoneId("tafira"),
                    T0),
                T0);
        JsonNode withResNode = JSON.readTree(ENVELOPES.serialize(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withRes)).envelopeJson());
        assertEventMatchesContract(withResNode);
        assertEquals("urbanmove.rides", withResNode.get("source").asText());
        assertEquals("RideStarted", withResNode.get("eventType").asText());
        assertEquals("res-0123", withResNode.get("payload").get("reservationId").asText());

        DomainEvent.RideStarted withoutRes = new DomainEvent.RideStarted(
                new RideDetails(
                    new RideId("ride-0457"),
                    new VehicleId("veh-0018"),
                    VehicleType.BIKE,
                    new UserId("usr-0007"),
                    Optional.empty(),
                    new ZoneId("las-canteras"),
                    T0),
                T0);
        JsonNode withoutResNode = JSON.readTree(ENVELOPES.serialize(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withoutRes)).envelopeJson());
        assertEventMatchesContract(withoutResNode);
        assertTrue(withoutResNode.get("payload").has("reservationId"));
        assertTrue(withoutResNode.get("payload").get("reservationId").isNull());
    }

    @Test
    void rideFinishedWithAndWithoutDistanceMatchesAsyncApiSchema() throws Exception {
        DomainEvent.RideFinished withDist = new DomainEvent.RideFinished(
                new RideDetails(
                    new RideId("ride-0456"),
                    new VehicleId("veh-0042"),
                    VehicleType.SCOOTER,
                    new UserId("usr-0007"),
                    Optional.empty(),
                    new ZoneId("tafira"),
                    T0),
                new RideCompletion(
                    new ZoneId("mesa-y-lopez"),
                    T0.plusSeconds(1350),
                    1350L,
                    Optional.of(new DistanceKm(new BigDecimal("6.4"))),
                    new Money(new BigDecimal("4.91"))),
                T0.plusSeconds(1350));
        JsonNode withDistNode = JSON.readTree(ENVELOPES.serialize(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withDist)).envelopeJson());
        assertEventMatchesContract(withDistNode);
        assertEquals("RideFinished", withDistNode.get("eventType").asText());
        assertEquals(6.4, withDistNode.get("payload").get("distanceKm").asDouble(), 0.001);
        assertEquals(4.91, withDistNode.get("payload").get("preliminaryCost").get("amount").asDouble(), 0.001);
        assertEquals("EUR", withDistNode.get("payload").get("preliminaryCost").get("currency").asText());

        DomainEvent.RideFinished withoutDist = new DomainEvent.RideFinished(
                new RideDetails(
                    new RideId("ride-0457"),
                    new VehicleId("veh-0018"),
                    VehicleType.BIKE,
                    new UserId("usr-0007"),
                    Optional.empty(),
                    new ZoneId("las-canteras"),
                    T0),
                new RideCompletion(
                    new ZoneId("tafira"),
                    T0.plusSeconds(740),
                    740L,
                    Optional.empty(),
                    new Money(new BigDecimal("1.80"))),
                T0.plusSeconds(740));
        JsonNode withoutDistNode = JSON.readTree(ENVELOPES.serialize(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withoutDist)).envelopeJson());
        assertEventMatchesContract(withoutDistNode);
        assertFalse(withoutDistNode.get("payload").has("distanceKm"));
    }
}
