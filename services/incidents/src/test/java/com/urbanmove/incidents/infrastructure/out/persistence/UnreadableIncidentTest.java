package com.urbanmove.incidents.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Datos guardados desconocidos o incompletos: nunca se leen como otra incidencia. */
class UnreadableIncidentTest {

    private static final Set<String> KEYS = Set.of("pk", "gsi1pk", "gsi1sk", "gsi2pk", "gsi2sk");
    private static final Open OPEN = Open.from(StoredIncidents.report(IncidentType.WithOrder.BREAKDOWN));

    @ParameterizedTest
    @MethodSource("com.urbanmove.incidents.infrastructure.out.persistence.StoredIncidents#all")
    void anyMissingAttributeIsReported(Incident incident) {
        for (String attribute : dataAttributesOf(incident).toList()) {
            boolean isOptional = incident.relay() instanceof Sending && attribute.equals("relayLastError");
            if (!isOptional) {
                Map<String, AttributeValue> values = valuesOf(incident);
                values.remove(attribute);
                assertUnreadable(values);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("com.urbanmove.incidents.infrastructure.out.persistence.StoredIncidents#all")
    void anyAttributeOfAnotherTypeIsReported(Incident incident) {
        dataAttributesOf(incident).forEach(attribute ->
                assertUnreadable(with(incident, attribute, AttributeValue.fromBool(true))));
    }

    @ParameterizedTest
    @CsvSource({
        "status, CLOSED", "relayState, LOST", "type, FIRE", "vehicleType, CAR", "incidentId, 0089",
        "userId, svc-incidents", "vehicleId, bike", "zoneId, Las Palmas", "reportedAt, yesterday",
        "correlationId, none", "lat, 91", "lon, east", "relayDueAt, soon"
    })
    void anUnknownValueIsReported(String attribute, String value) {
        assertUnreadable(with(OPEN, attribute, AttributeValue.fromS(value)));
    }

    @Test
    void aNumberOutOfRangeIsReported() {
        for (String version : List.of("0", "1.5", "99999999999999999999")) {
            assertUnreadable(with(OPEN, "version", AttributeValue.fromN(version)));
        }
    }

    @Test
    void aRelayThatContradictsTheIncidentIsReported() {
        assertUnreadable(with(OPEN, "relayState", AttributeValue.fromS("NOT_APPLICABLE")));
        assertUnreadable(with(OPEN, "type", AttributeValue.fromS("MISSING_VEHICLE")));
    }

    @Test
    void anIncompleteIdempotencyKeyIsReported() {
        UUID key = UUID.randomUUID();
        Item item = Item.of(ItemKey.ofIdempotency(key)).with(Attribute.INCIDENT_ID, "inc-1");
        UnreadableItemException unreadable =
                assertThrows(UnreadableItemException.class, () -> new IdempotencyItem(item).toRecord(key));
        assertEquals(ItemKey.ofIdempotency(key), unreadable.key());
        assertTrue(unreadable.getMessage().contains("fingerprint"));
    }

    private static void assertUnreadable(Map<String, AttributeValue> values) {
        IncidentItem stored = new IncidentItem(new Item(values));
        UnreadableItemException unreadable =
                assertThrows(UnreadableItemException.class, stored::toIncident, values::toString);
        assertEquals(new ItemKey("INCIDENT#inc-0089"), unreadable.key());
        assertTrue(unreadable.getMessage().startsWith("Cannot read item INCIDENT#inc-0089: "));
    }

    private static Stream<String> dataAttributesOf(Incident incident) {
        return valuesOf(incident).keySet().stream().filter(attribute -> !KEYS.contains(attribute));
    }

    private static Map<String, AttributeValue> with(Incident incident, String attribute, AttributeValue value) {
        Map<String, AttributeValue> values = valuesOf(incident);
        values.put(attribute, value);
        return values;
    }

    private static Map<String, AttributeValue> valuesOf(Incident incident) {
        return new HashMap<>(IncidentItem.of(incident).item().values());
    }
}
