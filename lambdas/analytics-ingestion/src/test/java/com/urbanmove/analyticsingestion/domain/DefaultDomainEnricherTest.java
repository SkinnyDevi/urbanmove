package com.urbanmove.analyticsingestion.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Enriquecimiento analítico de los 14 eventos hacia curated/domain=&lt;domain&gt;/. */
class DefaultDomainEnricherTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant INGESTED_AT = Instant.parse("2026-11-15T09:30:00.000Z");
    private final DomainEnrichmentStrategy enricher = new DefaultDomainEnricher();

    static Stream<Arguments> allFourteenEvents() {
        return Stream.of(
                Arguments.of("UserRegistered", "urbanmove.identity",
                        JSON.createObjectNode()
                                .put("userId", "usr-0007")
                                .put("emailHash", "a".repeat(64))
                                .put("fullNameHash", "b".repeat(64))
                                .put("role", "user"),
                        true, AnalyticsDomain.USERS, ZoneRef.NONE,
                        Optional.empty(), Optional.empty(), Optional.of("usr-0007"), false),

                Arguments.of("VehicleReserved", "urbanmove.reservations",
                        JSON.createObjectNode()
                                .put("reservationId", "res-0123")
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("userId", "usr-0007")
                                .put("zoneId", "tafira")
                                .put("expiresAt", "2026-11-15T09:15:00.000Z"),
                        false, AnalyticsDomain.RESERVATIONS, new ZoneId("tafira"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.of("usr-0007"), true),

                Arguments.of("ReservationCancelled", "urbanmove.reservations",
                        JSON.createObjectNode()
                                .put("reservationId", "res-0124")
                                .put("vehicleId", "veh-0051")
                                .put("vehicleType", "BIKE")
                                .put("userId", "usr-0011")
                                .put("zoneId", "triana"),
                        false, AnalyticsDomain.RESERVATIONS, new ZoneId("triana"),
                        Optional.of("veh-0051"), Optional.of(VehicleType.BIKE), Optional.of("usr-0011"), false),

                Arguments.of("ReservationExpired", "urbanmove.reservations",
                        JSON.createObjectNode()
                                .put("reservationId", "res-0125")
                                .put("vehicleId", "veh-0063")
                                .put("vehicleType", "SCOOTER")
                                .put("userId", "usr-0019")
                                .put("zoneId", "las-canteras")
                                .put("reservedAt", "2026-11-15T18:00:00.000Z")
                                .put("expiredAt", "2026-11-15T18:15:00.000Z"),
                        false, AnalyticsDomain.RESERVATIONS, new ZoneId("las-canteras"),
                        Optional.of("veh-0063"), Optional.of(VehicleType.SCOOTER), Optional.of("usr-0019"), false),

                Arguments.of("RideStarted", "urbanmove.rides",
                        JSON.createObjectNode()
                                .put("rideId", "ride-0456")
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("userId", "usr-0007")
                                .put("reservationId", "res-0123")
                                .put("originZoneId", "tafira")
                                .put("startedAt", "2026-11-15T09:05:00.000Z"),
                        false, AnalyticsDomain.RIDES, new ZoneId("tafira"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.of("usr-0007"), false),

                Arguments.of("RideStarted", "urbanmove.rides",
                        JSON.createObjectNode()
                                .put("rideId", "ride-0457")
                                .put("vehicleId", "veh-0043")
                                .put("vehicleType", "BIKE")
                                .put("userId", "usr-0008")
                                .put("originZoneId", "tafira")
                                .put("startedAt", "2026-11-15T09:05:00.000Z"),
                        false, AnalyticsDomain.RIDES, new ZoneId("tafira"),
                        Optional.of("veh-0043"), Optional.of(VehicleType.BIKE), Optional.of("usr-0008"), true),

                Arguments.of("RideFinished", "urbanmove.rides",
                        JSON.createObjectNode()
                                .put("rideId", "ride-0456")
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("userId", "usr-0007")
                                .put("originZoneId", "tafira")
                                .put("destinationZoneId", "mesa-y-lopez")
                                .put("startedAt", "2026-11-15T09:05:00.000Z")
                                .put("finishedAt", "2026-11-15T09:27:30.000Z")
                                .put("durationSeconds", 1350),
                        false, AnalyticsDomain.RIDES, new ZoneId("mesa-y-lopez"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.of("usr-0007"), false),

                Arguments.of("VehiclePurchased", "urbanmove.acquisitions",
                        JSON.createObjectNode()
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("model", "Segway Ninebot Max G30")
                                .put("purchaseDate", "2026-11-02")
                                .put("initialZoneId", "tafira"),
                        false, AnalyticsDomain.FLEET, new ZoneId("tafira"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("VehicleRetired", "urbanmove.inventory",
                        JSON.createObjectNode()
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("reason", "Chasis dañado"),
                        false, AnalyticsDomain.FLEET, ZoneRef.NONE,
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("VehicleBatteryLow", "urbanmove.telemetry",
                        JSON.createObjectNode()
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("batteryLevel", 12)
                                .put("threshold", 15)
                                .put("zoneId", "mesa-y-lopez"),
                        false, AnalyticsDomain.MAINTENANCE, new ZoneId("mesa-y-lopez"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("VehicleWithdrawnForMaintenance", "urbanmove.maintenance",
                        JSON.createObjectNode()
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("maintenanceOrderId", "mnt-0031")
                                .put("reason", "LOW_BATTERY")
                                .put("zoneId", "mesa-y-lopez")
                                .put("technicianId", "usr-tech-02"),
                        false, AnalyticsDomain.MAINTENANCE, new ZoneId("mesa-y-lopez"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("VehicleReturnedToService", "urbanmove.maintenance",
                        JSON.createObjectNode()
                                .put("vehicleId", "veh-0042")
                                .put("vehicleType", "SCOOTER")
                                .put("maintenanceOrderId", "mnt-0031")
                                .put("zoneId", "mesa-y-lopez")
                                .put("outOfServiceSeconds", 9000),
                        false, AnalyticsDomain.MAINTENANCE, new ZoneId("mesa-y-lopez"),
                        Optional.of("veh-0042"), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("RelocationOrderCreated", "urbanmove.relocation",
                        JSON.createObjectNode()
                                .put("relocationOrderId", "rel-0009")
                                .put("sourceZoneId", "las-canteras")
                                .put("targetZoneId", "tafira")
                                .put("vehicleType", "SCOOTER")
                                .put("quantity", 5)
                                .put("strategy", "THRESHOLD_RULE"),
                        false, AnalyticsDomain.OPERATIONS, new ZoneId("tafira"),
                        Optional.empty(), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("RelocationOrderCompleted", "urbanmove.relocation",
                        JSON.createObjectNode()
                                .put("relocationOrderId", "rel-0009")
                                .put("sourceZoneId", "las-canteras")
                                .put("targetZoneId", "tafira")
                                .put("vehicleType", "SCOOTER")
                                .put("delaySeconds", 600),
                        false, AnalyticsDomain.OPERATIONS, new ZoneId("tafira"),
                        Optional.empty(), Optional.of(VehicleType.SCOOTER), Optional.empty(), false),

                Arguments.of("DemandHotspotDetected", "urbanmove.relocation-engine",
                        JSON.createObjectNode()
                                .put("zoneId", "tafira")
                                .put("vehicleType", "SCOOTER")
                                .put("availableVehicles", 2)
                                .put("demandSignals", 14)
                                .put("strategy", "THRESHOLD_RULE")
                                .put("suggestedSourceZoneId", "las-canteras")
                                .put("suggestedQuantity", 5),
                        false, AnalyticsDomain.DEMAND, new ZoneId("tafira"),
                        Optional.empty(), Optional.of(VehicleType.SCOOTER), Optional.empty(), false)
        );
    }

    @ParameterizedTest
    @MethodSource("allFourteenEvents")
    void enrichesAllFourteenEventTypesIntoPrimaryDomainAndDimensions(
            String eventType,
            String source,
            ObjectNode payload,
            boolean piiPseudonymized,
            AnalyticsDomain expectedDomain,
            ZoneRef expectedZone,
            Optional<String> expectedVehicleId,
            Optional<VehicleType> expectedVehicleType,
            Optional<String> expectedUserId,
            boolean expectedDemandSignal) {
        EventEnvelope envelope = new EventEnvelope(
                UUID.fromString("11111111-2222-4333-8444-555555555555"),
                Instant.parse("2026-11-15T09:05:00.000Z"),
                source,
                eventType,
                "1.0.0",
                "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                payload);
        TrustedEvent trusted = new TrustedEvent(envelope, INGESTED_AT, piiPseudonymized, payload);

        CuratedRecord record = enricher.enrich(trusted);

        assertEquals(expectedDomain, record.domain());
        assertEquals(expectedZone, record.zoneRef());
        assertEquals(expectedVehicleId, record.vehicleId());
        assertEquals(expectedVehicleType, record.vehicleType());
        assertEquals(expectedUserId, record.userId());
        assertEquals(expectedDemandSignal, record.demandSignal());
        assertEquals("2026-11-15", record.timeSlot().eventDate());
        assertEquals("2026-11-15T09:00:00.000Z", record.timeSlot().hourStart());
        assertEquals("06-10", record.timeSlot().timeSlotLabel());
        assertEquals("2026-W46", record.timeSlot().periodWeek());
        assertEquals("2026-11", record.timeSlot().periodMonth());
        assertEquals("SUNDAY", record.timeSlot().dayOfWeek());
    }

    @Test
    void serializesZoneRefNoneAsJsonNullAndIncludesEnrichedFieldsWithoutCleartextPii() {
        ObjectNode pseudonymizedPayload = JSON.createObjectNode()
                .put("userId", "usr-0007")
                .put("emailHash", "a".repeat(64))
                .put("fullNameHash", "b".repeat(64))
                .put("role", "user");
        EventEnvelope envelope = new EventEnvelope(
                UUID.fromString("0b1e7a52-1c0f-4f7a-9b51-0a6f1c2d3e01"),
                Instant.parse("2026-11-15T08:55:00.000Z"),
                "urbanmove.identity",
                "UserRegistered",
                "1.0.0",
                "7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01",
                pseudonymizedPayload);
        CuratedRecord record = enricher.enrich(new TrustedEvent(envelope, INGESTED_AT, true, pseudonymizedPayload));

        ObjectNode json = record.toJson(JSON);

        assertEquals("users", json.get("domain").asText());
        assertTrue(json.has("zoneId") && json.get("zoneId").isNull(),
                "ZoneRef.NONE debe serializarse como null JSON, nunca como cadena mágica");
        assertTrue(json.has("vehicleId") && json.get("vehicleId").isNull());
        assertTrue(json.has("vehicleType") && json.get("vehicleType").isNull());
        assertEquals("usr-0007", json.get("userId").asText());
        assertEquals("2026-11-15", json.get("eventDate").asText());
        assertEquals("2026-11-15T08:00:00.000Z", json.get("hourStart").asText());
        assertEquals("06-10", json.get("timeSlotLabel").asText());
        assertEquals("2026-W46", json.get("periodWeek").asText());
        assertEquals("2026-11", json.get("periodMonth").asText());
        assertEquals("SUNDAY", json.get("dayOfWeek").asText());
        assertFalse(json.get("demandSignal").asBoolean());
        assertFalse(json.get("payload").has("email"));
        assertFalse(json.get("payload").has("fullName"));
    }
}
