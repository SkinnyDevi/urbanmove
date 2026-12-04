package com.urbanmove.history.contract;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.urbanmove.history.application.IncomingHistoryEvent;
import com.urbanmove.history.domain.HistoryEventType;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;
import com.urbanmove.history.domain.ZoneId;
import com.urbanmove.history.domain.ZoneRef;
import com.urbanmove.history.infrastructure.events.EventTranslator;

/** Comprueba que el traductor entiende los 12 ejemplos oficiales consumidos por history y rechaza los malformados. */
class EventTranslatorContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final EventTranslator TRANSLATOR = new EventTranslator(JSON);
    private static final Path EXAMPLES = findExamples();

    private static Path findExamples() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("docs/contracts/asyncapi/examples");
            if (Files.isDirectory(candidate)) 
                return candidate;
            
        }
		
        throw new IllegalStateException("docs/contracts/asyncapi/examples not found");
    }

    static Stream<String> consumedEvents() {
        return Stream.of(
                "VehiclePurchased", "VehicleReserved", "ReservationCancelled", "ReservationExpired",
                "RideStarted", "RideFinished", "VehicleBatteryLow", "VehicleWithdrawnForMaintenance",
                "VehicleReturnedToService", "RelocationOrderCreated", "RelocationOrderCompleted",
                "VehicleRetired");
    }

    private static String read(String eventType) throws Exception {
        return Files.readString(EXAMPLES.resolve(eventType + ".json"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("consumedEvents")
    void theOfficialExampleIsUnderstood(String eventType) throws Exception {
        String raw = read(eventType);
        JsonNode root = JSON.readTree(raw);

        Optional<IncomingHistoryEvent> result = TRANSLATOR.translate(raw);

        assertTrue(result.isPresent(), eventType + " debería consumirse");
        IncomingHistoryEvent event = result.get();
        assertEquals(HistoryEventType.valueOf(eventType), event.eventType());
        assertEquals(root.get("eventId").asText(), event.eventId().toString());
        assertEquals(root.get("correlationId").asText(), event.correlationId().toString());
        assertEquals(root.get("source").asText(), event.source());
        assertEquals(root.get("schemaVersion").asText(), event.schemaVersion());
        assertNotNull(event.timestamp());
        assertNotNull(event.payloadJson());
        assertFalse(event.payloadJson().isBlank());
    }

    @Test
    void extractsZonesVehiclesAndUsersAcrossSpecialEventShapes() throws Exception {
        IncomingHistoryEvent purchased = TRANSLATOR.translate(read("VehiclePurchased")).orElseThrow();
        assertEquals(new VehicleId("veh-0042"), purchased.vehicleId());
        assertEquals(List.of(new VehicleId("veh-0042")), purchased.indexedVehicleIds());
        assertNull(purchased.userId());
        assertEquals(new ZoneId("tafira"), purchased.zoneRef());

        IncomingHistoryEvent reserved = TRANSLATOR.translate(read("VehicleReserved")).orElseThrow();
        assertEquals(new VehicleId("veh-0042"), reserved.vehicleId());
        assertEquals(new UserId("usr-0007"), reserved.userId());
        assertEquals(new ZoneId("tafira"), reserved.zoneRef());

        IncomingHistoryEvent started = TRANSLATOR.translate(read("RideStarted")).orElseThrow();
        assertEquals(new ZoneId("tafira"), started.zoneRef());
        assertEquals(new UserId("usr-0007"), started.userId());

        IncomingHistoryEvent finished = TRANSLATOR.translate(read("RideFinished")).orElseThrow();
        assertEquals(new ZoneId("mesa-y-lopez"), finished.zoneRef());
        assertEquals(new UserId("usr-0007"), finished.userId());

        IncomingHistoryEvent returned = TRANSLATOR.translate(read("VehicleReturnedToService")).orElseThrow();
        assertNull(returned.userId());
        assertNotNull(returned.vehicleId());
        assertTrue(returned.zoneRef().isPresent());

        IncomingHistoryEvent relCreated = TRANSLATOR.translate(read("RelocationOrderCreated")).orElseThrow();
        assertNull(relCreated.vehicleId());
        assertTrue(relCreated.indexedVehicleIds().isEmpty());
        assertNull(relCreated.userId());
        assertEquals(new ZoneId("tafira"), relCreated.zoneRef());

        IncomingHistoryEvent relCompleted = TRANSLATOR.translate(read("RelocationOrderCompleted")).orElseThrow();
        assertNull(relCompleted.vehicleId());
        assertEquals(5, relCompleted.indexedVehicleIds().size());
        assertTrue(relCompleted.indexedVehicleIds().contains(new VehicleId("veh-0063")));
        assertTrue(relCompleted.indexedVehicleIds().contains(new VehicleId("veh-0094")));
        assertNull(relCompleted.userId());
        assertEquals(new ZoneId("tafira"), relCompleted.zoneRef());

        IncomingHistoryEvent retired = TRANSLATOR.translate(read("VehicleRetired")).orElseThrow();
        assertEquals(new VehicleId("veh-0042"), retired.vehicleId());
        assertEquals(List.of(new VehicleId("veh-0042")), retired.indexedVehicleIds());
        assertNull(retired.userId());
        assertSame(ZoneRef.NONE, retired.zoneRef());
        assertFalse(retired.zoneRef().isPresent());
    }

    @Test
    void unsubscribedEventsAreIgnored() throws Exception {
        assertTrue(TRANSLATOR.translate(read("UserRegistered")).isEmpty());
        assertTrue(TRANSLATOR.translate(read("DemandHotspotDetected")).isEmpty());
    }

    @Test
    void malformedEventsThrowMalformedEventException() throws Exception {
        assertThrows(EventTranslator.MalformedEventException.class, () -> TRANSLATOR.translate("{not json"));

        for (String requiredEnvelopeField : List.of("eventId", "correlationId", "timestamp", "source", "schemaVersion", "payload")) {
            ObjectNode missingEnvelope = (ObjectNode) JSON.readTree(read("VehicleReserved"));
            missingEnvelope.remove(requiredEnvelopeField);
            assertThrows(EventTranslator.MalformedEventException.class,
                    () -> TRANSLATOR.translate(missingEnvelope.toString()),
                    "Missing envelope field: " + requiredEnvelopeField);
        }

        ObjectNode badUuid = (ObjectNode) JSON.readTree(read("VehicleReserved"));
        badUuid.put("eventId", "not-a-uuid");
        assertThrows(EventTranslator.MalformedEventException.class, () -> TRANSLATOR.translate(badUuid.toString()));

        ObjectNode badCorr = (ObjectNode) JSON.readTree(read("VehicleReserved"));
        badCorr.put("correlationId", "not-a-uuid");
        assertThrows(EventTranslator.MalformedEventException.class, () -> TRANSLATOR.translate(badCorr.toString()));

        ObjectNode missingVehicle = (ObjectNode) JSON.readTree(read("VehicleReserved"));
        ((ObjectNode) missingVehicle.get("payload")).remove("vehicleId");
        assertThrows(EventTranslator.MalformedEventException.class, () -> TRANSLATOR.translate(missingVehicle.toString()));

        ObjectNode emptyRelocationVehicles = (ObjectNode) JSON.readTree(read("RelocationOrderCompleted"));
        ((ObjectNode) emptyRelocationVehicles.get("payload")).putArray("vehicleIds");
        assertThrows(EventTranslator.MalformedEventException.class,
                () -> TRANSLATOR.translate(emptyRelocationVehicles.toString()));
    }
}
