package com.urbanmove.reservations.infrastructure.in.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Tests unitarios de la capa anticorrupción `EventTranslator` (RideStarted, RideFinished, ignorados y mal formados). */
final class EventTranslatorTest {

    private final EventTranslator translator = new EventTranslator(new ObjectMapper());

    @Test
    void translatesValidRideStartedWithAndWithoutReservationId() {
        String withReservation = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T09:05:00.000Z",
                  "source": "urbanmove.rides",
                  "eventType": "RideStarted",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "rideId": "ride-0456",
                    "vehicleId": "veh-0042",
                    "vehicleType": "SCOOTER",
                    "userId": "usr-0007",
                    "reservationId": "res-0123",
                    "originZoneId": "tafira",
                    "startedAt": "2026-11-15T09:05:00.000Z"
                  }
                }
                """;
        var res = translator.translate(withReservation);
        assertTrue(res.isPresent());
        var started = assertInstanceOf(EventTranslator.TranslatedEvent.RideStarted.class, res.get());
        assertEquals(new RideId("ride-0456"), started.command().rideId());
        assertEquals(new VehicleId("veh-0042"), started.command().vehicleId());
        assertEquals(Optional.of(new ReservationId("res-0123")), started.command().reservationId());
        assertEquals(Optional.of("22222222-2222-4222-8222-222222222222"), translator.extractCorrelationId(withReservation));

        String withoutReservation = withReservation.replace("\"res-0123\"", "null");
        var startedNoRes = assertInstanceOf(
                EventTranslator.TranslatedEvent.RideStarted.class,
                translator.translate(withoutReservation).orElseThrow());
        assertEquals(Optional.empty(), startedNoRes.command().reservationId());
    }

    @Test
    void translatesValidRideFinished() {
        String body = """
                {
                  "eventId": "33333333-3333-4333-8333-333333333333",
                  "timestamp": "2026-11-15T09:20:00.000Z",
                  "source": "urbanmove.rides",
                  "eventType": "RideFinished",
                  "schemaVersion": "1.0.0",
                  "correlationId": "44444444-4444-4444-8444-444444444444",
                  "payload": {
                    "rideId": "ride-0456",
                    "vehicleId": "veh-0042",
                    "vehicleType": "SCOOTER",
                    "userId": "usr-0007",
                    "originZoneId": "tafira",
                    "destinationZoneId": "triana",
                    "startedAt": "2026-11-15T09:05:00.000Z",
                    "finishedAt": "2026-11-15T09:20:00.000Z",
                    "durationSeconds": 900,
                    "preliminaryCost": { "amount": 3.55, "currency": "EUR" }
                  }
                }
                """;
        var finished = assertInstanceOf(
                EventTranslator.TranslatedEvent.RideFinished.class,
                translator.translate(body).orElseThrow());
        assertEquals(new RideId("ride-0456"), finished.command().rideId());
        assertEquals(new VehicleId("veh-0042"), finished.command().vehicleId());
    }

    @Test
    void ignoresOtherEventTypesReturningEmpty() {
        String body = """
                {
                  "eventId": "55555555-5555-4555-8555-555555555555",
                  "timestamp": "2026-11-15T09:00:00.000Z",
                  "source": "urbanmove.reservations",
                  "eventType": "VehicleReserved",
                  "schemaVersion": "1.0.0",
                  "correlationId": "66666666-6666-4666-8666-666666666666",
                  "payload": {}
                }
                """;
        assertTrue(translator.translate(body).isEmpty());
    }

    @Test
    void throwsMalformedEventExceptionOnBrokenJsonWrongSourceOrInvalidPayload() {
        assertThrows(MalformedEventException.class, () -> translator.translate("{broken"));
        assertThrows(MalformedEventException.class, () -> translator.translate(""));
        // Fuente incorrecta para RideStarted
        String badSource = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T09:05:00.000Z",
                  "source": "urbanmove.other",
                  "eventType": "RideStarted",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "rideId": "ride-0456",
                    "vehicleId": "veh-0042",
                    "vehicleType": "SCOOTER",
                    "userId": "usr-0007",
                    "reservationId": null,
                    "originZoneId": "tafira",
                    "startedAt": "2026-11-15T09:05:00.000Z"
                  }
                }
                """;
        assertThrows(MalformedEventException.class, () -> translator.translate(badSource));

        // Falta reservationId (campo obligatorio nullable en RideStarted)
        String missingResId = badSource
                .replace("urbanmove.other", "urbanmove.rides")
                .replace("\"reservationId\": null,", "");
        assertThrows(MalformedEventException.class, () -> translator.translate(missingResId));

        // rideId por encima de RideId.MAX_LENGTH (64) se rechaza limpiamente en la frontera anticorrupción (M3)
        String oversizedRideId = badSource
                .replace("urbanmove.other", "urbanmove.rides")
                .replace("ride-0456", "ride-" + "a".repeat(RideId.MAX_LENGTH));
        assertThrows(MalformedEventException.class, () -> translator.translate(oversizedRideId));
    }

    /** Un campo ausente se nombra sin prefijo; uno mal formado, con la ruta completa. */
    @Test
    void malformedFieldsKeepTheirMessages() {
        String valid = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T09:20:00.000Z",
                  "source": "urbanmove.rides",
                  "eventType": "RideFinished",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "rideId": "ride-0456",
                    "vehicleId": "veh-0042",
                    "vehicleType": "SCOOTER",
                    "userId": "usr-0007",
                    "originZoneId": "tafira",
                    "destinationZoneId": "triana",
                    "startedAt": "2026-11-15T09:05:00.000Z",
                    "finishedAt": "2026-11-15T09:20:00.000Z"
                  }
                }
                """;
        for (String field : List.of(
                "rideId", "vehicleId", "vehicleType", "userId", "originZoneId", "destinationZoneId", "startedAt", "finishedAt")) {
            assertEquals(
                    "Missing or invalid field '" + field + "'",
                    messageFor(valid.replace("\"" + field + "\"", "\"other\"")));
        }
        assertEquals(
                "Invalid field 'payload.rideId': must match ^ride-[a-z0-9-]+$", messageFor(valid.replace("ride-0456", "x")));
        assertEquals(
                "Invalid field 'payload.vehicleType': must be one of: BIKE, SCOOTER",
                messageFor(valid.replace("SCOOTER", "CAR")));
        assertEquals(
                "Invalid field 'payload.destinationZoneId': must match ^[a-z0-9-]+$",
                messageFor(valid.replace("triana", "TRIANA")));
        assertEquals(
                "Field 'payload.startedAt' must be a valid ISO-8601 instant",
                messageFor(valid.replace("2026-11-15T09:05:00.000Z", "ayer")));
        assertEquals(
                "Field 'eventId' must be a valid UUID",
                messageFor(valid.replace("11111111-1111-4111-8111-111111111111", "1-1-1-1-1")));
        assertEquals(Optional.empty(), translator.extractCorrelationId(valid.replace("22222222-2222", "2-2")));
    }

    @Test
    void reservationIdMustBePresentAndTextOrNull() {
        String withReservation = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T09:05:00.000Z",
                  "source": "urbanmove.rides",
                  "eventType": "RideStarted",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "rideId": "ride-0456",
                    "vehicleId": "veh-0042",
                    "vehicleType": "SCOOTER",
                    "userId": "usr-0007",
                    "reservationId": "res-0123",
                    "originZoneId": "tafira",
                    "startedAt": "2026-11-15T09:05:00.000Z"
                  }
                }
                """;
        assertEquals(
                "Missing required field 'payload.reservationId'",
                messageFor(withReservation.replace("\"reservationId\"", "\"other\"")));
        assertEquals(
                "Field 'payload.reservationId' must be a string or null",
                messageFor(withReservation.replace("\"res-0123\"", "7")));
        assertEquals(
                "Invalid field 'payload.reservationId': must match ^res-[a-z0-9-]+$",
                messageFor(withReservation.replace("res-0123", "x")));
        assertEquals(
                "Missing or invalid payload object",
                messageFor(withReservation.replace("\"payload\"", "\"other\"")));
    }

    private String messageFor(String body) {
        return assertThrows(MalformedEventException.class, () -> translator.translate(body)).getMessage();
    }
}
