package com.urbanmove.history.interfaces.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

import com.urbanmove.history.domain.HistoryEvent;

/** DTOs de respuesta alineados con docs/contracts/openapi/history.yaml. */
public final class HistoryResponses {
    private HistoryResponses() {
    }

    public record EventItem(
            String eventId,
            String timestamp,
            String source,
            String eventType,
            String schemaVersion,
            String correlationId,
            String vehicleId,
            String userId,
            String zoneId,
            String recordedAt,
            JsonNode payload) {

        public static EventItem from(HistoryEvent event, ObjectMapper json) {
            JsonNode payloadNode;
            try {
                payloadNode = json.readTree(event.payloadJson());
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Invalid stored payloadJson for event " + event.eventId(), exception);
            }
			
            return new EventItem(
                    event.eventId().toString(),
                    event.timestamp().toString(),
                    event.source(),
                    event.eventType().name(),
                    event.schemaVersion(),
                    event.correlationId().toString(),
                    event.vehicleId() == null ? null : event.vehicleId().value(),
                    event.userId() == null ? null : event.userId().value(),
                    event.zoneRef().asNullableValue(),
                    event.recordedAt().toString(),
                    payloadNode);
        }
    }

    public record EventPage(List<EventItem> items, String nextCursor) {
    }

    public record VehiclePage(String vehicleId, List<EventItem> items, String nextCursor) {
    }

    public record UserPage(String userId, List<EventItem> items, String nextCursor) {
    }
}
