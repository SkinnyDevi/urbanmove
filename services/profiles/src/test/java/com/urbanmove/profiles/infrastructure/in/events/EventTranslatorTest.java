package com.urbanmove.profiles.infrastructure.in.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.ports.in.events.ApplyUserRegistered;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Tests unitarios de EventTranslator: traducción de UserRegistered, descarte de otros eventos y rechazo de malformados. */
final class EventTranslatorTest {

    private final EventTranslator translator = new EventTranslator(new ObjectMapper());

    @Test
    void translatesValidUserRegisteredEvent() {
        UUID eventId = UUID.fromString("11111111-1111-4111-8111-111111111111");
        String body = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T10:30:00.000Z",
                  "source": "urbanmove.identity",
                  "eventType": "UserRegistered",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "userId": "usr-0007",
                    "email": "LAURA@Example.COM",
                    "fullName": "  Laura Santana  ",
                    "role": "user"
                  }
                }
                """;

        Optional<ApplyUserRegistered.Command> result = translator.translate(body);

        assertTrue(result.isPresent());
        ApplyUserRegistered.Command command = result.get();
        assertEquals(eventId, command.eventId());
        assertEquals(new UserId("usr-0007"), command.userId());
        assertEquals(new EmailAddress("laura@example.com"), command.email());
        assertEquals(new FullName("Laura Santana"), command.fullName());
    }

    @Test
    void ignoresNonConsumedEventTypesReturningEmpty() {
        String body = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T10:30:00.000Z",
                  "source": "urbanmove.acquisitions",
                  "eventType": "VehiclePurchased",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "vehicleId": "veh-001"
                  }
                }
                """;

        assertTrue(translator.translate(body).isEmpty());
    }

    @Test
    void rejectsBrokenJsonAndNonObjectBodies() {
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate("{not-json"));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(""));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate("[]"));
    }

    @Test
    void extractsCorrelationIdViaJsonTreeAndReturnsEmptyWhenMissingOrBroken() {
        String valid = "{\"correlationId\":\"22222222-2222-4222-8222-222222222222\"}";
        assertEquals(Optional.of("22222222-2222-4222-8222-222222222222"), translator.extractCorrelationId(valid));
        assertEquals(Optional.empty(), translator.extractCorrelationId("{\"correlationId\":\"not-a-uuid\"}"));
        assertEquals(Optional.empty(), translator.extractCorrelationId("{broken"));
        assertEquals(Optional.empty(), translator.extractCorrelationId(null));
    }

    @Test
    void rejectsInvalidEnvelopeMetadata() {
        String wrongSource = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T10:30:00.000Z",
                  "source": "urbanmove.other",
                  "eventType": "UserRegistered",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "userId": "usr-0007",
                    "email": "laura@example.com",
                    "fullName": "Laura Santana",
                    "role": "user"
                  }
                }
                """;
        String badEventId = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("11111111-1111-4111-8111-111111111111", "not-a-uuid");
        String badTimestamp = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("2026-11-15T10:30:00.000Z", "not-a-date");
        String badCorrelation = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("22222222-2222-4222-8222-222222222222", "not-a-uuid");
        String badSchemaVersion = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("\"1.0.0\"", "\"1.0\"");
        String incompatibleMajorVersion = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("\"1.0.0\"", "\"9.0.0\"");
        String missingSchemaVersion = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("\"schemaVersion\": \"1.0.0\",", "");
        String minorBumpVersion = wrongSource
                .replace("urbanmove.other", "urbanmove.identity")
                .replace("\"1.0.0\"", "\"1.2.0\"");

        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(wrongSource));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(badEventId));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(badTimestamp));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(badCorrelation));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(badSchemaVersion));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(incompatibleMajorVersion));
        assertThrows(EventTranslator.MalformedEventException.class, () -> translator.translate(missingSchemaVersion));
        assertTrue(translator.translate(minorBumpVersion).isPresent());
    }

    @Test
    void rejectsInvalidPayloadFields() {
        String base = """
                {
                  "eventId": "11111111-1111-4111-8111-111111111111",
                  "timestamp": "2026-11-15T10:30:00.000Z",
                  "source": "urbanmove.identity",
                  "eventType": "UserRegistered",
                  "schemaVersion": "1.0.0",
                  "correlationId": "22222222-2222-4222-8222-222222222222",
                  "payload": {
                    "userId": "usr-0007",
                    "email": "laura@example.com",
                    "fullName": "Laura Santana",
                    "role": "user"
                  }
                }
                """;

        assertThrows(
                EventTranslator.MalformedEventException.class,
                () -> translator.translate(base.replace("usr-0007", "bad-id")));
        assertThrows(
                EventTranslator.MalformedEventException.class,
                () -> translator.translate(base.replace("laura@example.com", "not-an-email")));
        assertThrows(
                EventTranslator.MalformedEventException.class,
                () -> translator.translate(base.replace("Laura Santana", "   ")));
        assertThrows(
                EventTranslator.MalformedEventException.class,
                () -> translator.translate(base.replace("\"user\"", "\"superuser\"")));
        assertThrows(
                EventTranslator.MalformedEventException.class,
                () -> translator.translate(base.replace("\"role\": \"user\"", "\"extra\": \"missing\"")));
    }
}
