package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/** Enriquecimiento por defecto para los 14 eventos oficiales de UrbanMove. */
public final class DefaultDomainEnricher implements DomainEnrichmentStrategy {
    private record EventMapping(
            AnalyticsDomain domain,
            String zoneField,
            Predicate<ObjectNode> demandSignalRule) {
    }

    private static final Predicate<ObjectNode> NEVER = payload -> false;
    private static final Predicate<ObjectNode> ALWAYS = payload -> true;
    private static final Predicate<ObjectNode> SPONTANEOUS_RIDE =
            payload -> optionalText(payload, "reservationId") == null;

    private static final Map<String, EventMapping> MAPPINGS = Map.ofEntries(
            Map.entry("UserRegistered", new EventMapping(AnalyticsDomain.USERS, null, NEVER)),
            Map.entry("VehicleReserved", new EventMapping(AnalyticsDomain.RESERVATIONS, "zoneId", ALWAYS)),
            Map.entry("ReservationCancelled", new EventMapping(AnalyticsDomain.RESERVATIONS, "zoneId", NEVER)),
            Map.entry("ReservationExpired", new EventMapping(AnalyticsDomain.RESERVATIONS, "zoneId", NEVER)),
            Map.entry("RideStarted", new EventMapping(AnalyticsDomain.RIDES, "originZoneId", SPONTANEOUS_RIDE)),
            Map.entry("RideFinished", new EventMapping(AnalyticsDomain.RIDES, "destinationZoneId", NEVER)),
            Map.entry("VehiclePurchased", new EventMapping(AnalyticsDomain.FLEET, "initialZoneId", NEVER)),
            Map.entry("VehicleRetired", new EventMapping(AnalyticsDomain.FLEET, null, NEVER)),
            Map.entry("VehicleBatteryLow", new EventMapping(AnalyticsDomain.MAINTENANCE, "zoneId", NEVER)),
            Map.entry("VehicleWithdrawnForMaintenance", new EventMapping(AnalyticsDomain.MAINTENANCE, "zoneId", NEVER)),
            Map.entry("VehicleReturnedToService", new EventMapping(AnalyticsDomain.MAINTENANCE, "zoneId", NEVER)),
            Map.entry("RelocationOrderCreated", new EventMapping(AnalyticsDomain.OPERATIONS, "targetZoneId", NEVER)),
            Map.entry("RelocationOrderCompleted", new EventMapping(AnalyticsDomain.OPERATIONS, "targetZoneId", NEVER)),
            Map.entry("DemandHotspotDetected", new EventMapping(AnalyticsDomain.DEMAND, "zoneId", NEVER))
    );

    @Override
    public CuratedRecord enrich(TrustedEvent trustedEvent) {
        Objects.requireNonNull(trustedEvent, "trustedEvent");
        EventEnvelope envelope = trustedEvent.envelope();
        EventMapping mapping = MAPPINGS.get(envelope.eventType());
        if (mapping == null) {
            throw new IllegalArgumentException("Unsupported eventType for enrichment: " + envelope.eventType());
        }

        ObjectNode payload = trustedEvent.payload();
        ZoneRef zoneRef = mapping.zoneField() == null
                ? ZoneRef.NONE
                : ZoneRef.ofNullable(optionalText(payload, mapping.zoneField()));

        return new CuratedRecord(
                mapping.domain(),
                envelope,
                trustedEvent.ingestedAt(),
                TimeSlot.from(envelope.timestamp()),
                zoneRef,
                optionalText(payload, "vehicleId"),
                optionalText(payload, "vehicleType"),
                optionalText(payload, "userId"),
                mapping.demandSignalRule().test(payload),
                payload);
    }

    private static String optionalText(ObjectNode payload, String field) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
		
        String text = node.asText();
        return text.isBlank() ? null : text;
    }
}
