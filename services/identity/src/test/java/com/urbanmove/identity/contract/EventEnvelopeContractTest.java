package com.urbanmove.identity.contract;

import static com.urbanmove.identity.contract.Contracts.assertEventMatchesContract;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.DomainEvent;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.infrastructure.out.events.EventEnvelopes;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Test unitario puro que valida la serialización de `UserRegistered` contra AsyncAPI. */
final class EventEnvelopeContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void userRegisteredEnvelopeMatchesAsyncApiSchema() throws Exception {
        EventEnvelopes envelopes = new EventEnvelopes(JSON);
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        DomainEvent.UserRegistered event = new DomainEvent.UserRegistered(
                new UserId("usr-0007"),
                new EmailAddress("laura@example.com"),
                new FullName("Laura Santana"),
                Role.USER,
                Instant.parse("2026-11-15T08:55:00.123Z"));

        String raw = envelopes.toJson(new EventDispatcher.OutgoingEvent(eventId, correlationId, event));
        JsonNode node = JSON.readTree(raw);

        assertEventMatchesContract(node);
        assertEquals("urbanmove.identity", node.get("source").asText());
        assertEquals("UserRegistered", node.get("eventType").asText());
        assertEquals("1.0.0", node.get("schemaVersion").asText());
        assertEquals(eventId.toString(), node.get("eventId").asText());
        assertEquals(correlationId.toString(), node.get("correlationId").asText());
        assertEquals("2026-11-15T08:55:00.123Z", node.get("timestamp").asText());
        assertEquals("usr-0007", node.get("payload").get("userId").asText());
        assertEquals("laura@example.com", node.get("payload").get("email").asText());
        assertEquals("Laura Santana", node.get("payload").get("fullName").asText());
        assertEquals("user", node.get("payload").get("role").asText());
    }
}
