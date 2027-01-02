package com.urbanmove.reservations.contract;

import static com.urbanmove.reservations.contract.Contracts.assertEventMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.DomainEvent;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.infrastructure.out.events.EventEnvelopes;
import com.urbanmove.reservations.integration.RideEventFixtures;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Test unitario puro que valida la serialización de los 3 eventos de reservations contra AsyncAPI. */
final class EventEnvelopeContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final EventEnvelopes ENVELOPES = new EventEnvelopes(JSON);
    private static final Instant T0 = Instant.parse("2026-11-15T09:00:00Z");
    private static final Instant EXP = Instant.parse("2026-11-15T09:15:00Z");

    @Test
    void vehicleReservedEnvelopeMatchesAsyncApiSchema() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        DomainEvent.VehicleReserved event = new DomainEvent.VehicleReserved(
                new ReservationDetails(
                        new ReservationId("res-0123"), new VehicleId("veh-0042"), VehicleType.SCOOTER, new UserId("usr-0007"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                T0);

        JsonNode node = JSON.readTree(ENVELOPES.toJson(new EventDispatcher.OutgoingEvent(eventId, correlationId, event)));
        assertEventMatchesContract(node);
        assertEquals("urbanmove.reservations", node.get("source").asText());
        assertEquals("VehicleReserved", node.get("eventType").asText());
        assertEquals("1.0.0", node.get("schemaVersion").asText());
        assertEquals("2026-11-15T09:00:00.000Z", node.get("timestamp").asText());
        assertEquals("2026-11-15T09:15:00.000Z", node.get("payload").get("expiresAt").asText());
    }

    @Test
    void reservationCancelledEnvelopeWithAndWithoutReasonMatchesAsyncApiSchema() throws Exception {
        DomainEvent.ReservationCancelled withReason = new DomainEvent.ReservationCancelled(
                new ReservationDetails(
                        new ReservationId("res-0123"), new VehicleId("veh-0042"), VehicleType.BIKE, new UserId("usr-0007"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                Optional.of(CancellationReason.systemCompensationVehicleTaken(new RideId("ride-0456"))),
                T0.plusSeconds(120));

        JsonNode withReasonNode = JSON.readTree(ENVELOPES.toJson(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withReason)));
        assertEventMatchesContract(withReasonNode);
        assertEquals(
                "SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-0456",
                withReasonNode.get("payload").get("reason").asText());

        DomainEvent.ReservationCancelled withoutReason = new DomainEvent.ReservationCancelled(
                new ReservationDetails(
                        new ReservationId("res-0124"), new VehicleId("veh-0042"), VehicleType.BIKE, new UserId("usr-0007"), new ZoneId("tafira"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                Optional.empty(),
                T0.plusSeconds(120));

        JsonNode withoutReasonNode = JSON.readTree(ENVELOPES.toJson(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), withoutReason)));
        assertEventMatchesContract(withoutReasonNode);
        assertFalse(withoutReasonNode.get("payload").has("reason"), "Empty reason must be omitted from JSON");
    }

    @Test
    void reservationExpiredEnvelopeMatchesAsyncApiSchema() throws Exception {
        DomainEvent.ReservationExpired event = new DomainEvent.ReservationExpired(
                new ReservationDetails(
                        new ReservationId("res-0125"), new VehicleId("veh-0042"), VehicleType.SCOOTER, new UserId("usr-0007"), new ZoneId("triana"),
                        new ReservationWindow(T0, EXP), UUID.randomUUID()),
                EXP,
                EXP);

        JsonNode node = JSON.readTree(ENVELOPES.toJson(
                new EventDispatcher.OutgoingEvent(UUID.randomUUID(), UUID.randomUUID(), event)));
        assertEventMatchesContract(node);
        assertEquals("ReservationExpired", node.get("eventType").asText());
        assertEquals("2026-11-15T09:00:00.000Z", node.get("payload").get("reservedAt").asText());
        assertEquals("2026-11-15T09:15:00.000Z", node.get("payload").get("expiredAt").asText());
    }

    @Test
    void integrationFixturesRideStartedAndRideFinishedMatchAsyncApiSchemaM6() throws Exception {
        JsonNode startedWithRes = JSON.readTree(RideEventFixtures.rideStartedJson(
                UUID.randomUUID(),
                "ride-0456",
                "veh-0042",
                "SCOOTER",
                "usr-0007",
                "res-0123",
                "tafira",
                T0,
                UUID.randomUUID()));
        assertEventMatchesContract(startedWithRes);

        JsonNode startedWithoutRes = JSON.readTree(RideEventFixtures.rideStartedJson(
                UUID.randomUUID(),
                "ride-0457",
                "veh-0042",
                "BIKE",
                "usr-0007",
                null,
                "tafira",
                T0,
                UUID.randomUUID()));
        assertEventMatchesContract(startedWithoutRes);

        JsonNode finished = JSON.readTree(RideEventFixtures.rideFinishedJson(
                UUID.randomUUID(),
                "ride-0456",
                "veh-0042",
                "SCOOTER",
                "usr-0007",
                "tafira",
                "triana",
                T0,
                EXP,
                UUID.randomUUID()));
        assertEventMatchesContract(finished);
    }
}
