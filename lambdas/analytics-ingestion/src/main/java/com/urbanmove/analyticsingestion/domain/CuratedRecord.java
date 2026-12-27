package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Registro analítico enriquecido por dominio listo para curated/--/events/.
 **/
public record CuratedRecord(
		AnalyticsDomain domain,
		EventEnvelope envelope,
		Instant ingestedAt,
		TimeSlot timeSlot,
		ZoneRef zoneRef,
		Optional<String> vehicleId,
		Optional<VehicleType> vehicleType,
		Optional<String> userId,
		boolean demandSignal,
		ObjectNode payload) {

	public CuratedRecord {
		Objects.requireNonNull(domain, "domain");
		Objects.requireNonNull(envelope, "envelope");
		Objects.requireNonNull(ingestedAt, "ingestedAt");
		Objects.requireNonNull(timeSlot, "timeSlot");
		Objects.requireNonNull(zoneRef, "zoneRef");
		Objects.requireNonNull(vehicleId, "vehicleId");
		Objects.requireNonNull(vehicleType, "vehicleType");
		Objects.requireNonNull(userId, "userId");
		Objects.requireNonNull(payload, "payload");
		payload = payload.deepCopy();
	}

	public ObjectNode toJson(ObjectMapper mapper) {
		Objects.requireNonNull(mapper, "mapper");
		ObjectNode node = mapper.createObjectNode();
		node.put("domain", domain.slug());
		node.put("eventId", envelope.eventId().toString());
		node.put("eventType", envelope.eventType());
		node.put("source", envelope.source());
		node.put("schemaVersion", envelope.schemaVersion());
		node.put("correlationId", envelope.correlationId());
		node.put("timestamp", EventEnvelope.UTC_ISO_MILLIS.format(envelope.timestamp()));
		node.put("ingestedAt", EventEnvelope.UTC_ISO_MILLIS.format(ingestedAt));
		node.put("eventDate", timeSlot.eventDate());
		node.put("hourStart", timeSlot.hourStart());
		node.put("timeSlotLabel", timeSlot.timeSlotLabel());
		node.put("periodWeek", timeSlot.periodWeek());
		node.put("periodMonth", timeSlot.periodMonth());
		node.put("dayOfWeek", timeSlot.dayOfWeek());

		if (zoneRef.isPresent())
			node.put("zoneId", zoneRef.asNullableValue());
		else
			node.putNull("zoneId");

		putOptional(node, "vehicleId", vehicleId);
		putOptional(node, "vehicleType", vehicleType.map(VehicleType::name));
		putOptional(node, "userId", userId);
		node.put("demandSignal", demandSignal);
		node.set("payload", payload.deepCopy());

		return node;
	}

	private static void putOptional(ObjectNode node, String field, Optional<String> value) {
		value.ifPresentOrElse(text -> node.put(field, text), () -> node.putNull(field));
	}
}
