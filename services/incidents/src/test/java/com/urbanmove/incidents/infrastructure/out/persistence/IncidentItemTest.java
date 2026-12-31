package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.architecture.TransitionTable.concreteTypes;
import static com.urbanmove.incidents.unit.IncidentSamples.INCIDENT_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.handling.Handling;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Rejected;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.incident.type.WithoutOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import com.urbanmove.incidents.infrastructure.out.persistence.DynamoIdempotencyStore.IdempotencyItem;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.Attribute;
import com.urbanmove.incidents.infrastructure.out.persistence.Item.UnreadableItemException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Ida y vuelta de la incidencia por su elemento guardado; un dato desconocido o incompleto nunca se lee como otra. */
class IncidentItemTest {

    private static final Set<String> IMPOSSIBLE = Set.of("Resolved with Queued", "Rejected with Queued");
    private static final Set<String> KEYS = Set.of("pk", "gsi1pk", "gsi1sk", "gsi2pk", "gsi2sk");
    private static final Open OPEN = Open.from(StoredIncidents.report(WithOrder.BREAKDOWN));

    @ParameterizedTest
    @MethodSource("com.urbanmove.incidents.infrastructure.out.persistence.StoredIncidents#all")
    void everyIncidentIsReadExactlyAsItWasStored(Incident incident) {
        assertEquals(incident, storedAndRead(incident));
    }

    @Test
    void theSamplesCoverEveryPossibleStateAndRelay() {
        Set<String> expected = new TreeSet<>();
        for (String state : concreteTypes(Incident.class)) {
            concreteTypes(MaintenanceRelay.class).forEach(relay -> expected.add(state + " with " + relay));
        }
        expected.removeAll(IMPOSSIBLE);
        Set<String> covered = StoredIncidents.all()
                .map(incident -> nameOf(incident) + " with " + nameOf(incident.relay()))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(expected, covered);
    }

    @Test
    void theSamplesCoverEveryHandlingOfARejectedIncident() {
        Set<String> covered = StoredIncidents.all()
                .filter(Rejected.class::isInstance)
                .map(incident -> nameOf(((Rejected) incident).handling()))
                .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(concreteTypes(Handling.class), covered);
    }

    @ParameterizedTest
    @MethodSource("everyType")
    void everyIncidentTypeIsKept(IncidentType type) {
        Incident incident = Open.from(StoredIncidents.report(type));
        assertEquals(incident, storedAndRead(incident));
    }

    private static Stream<IncidentType> everyType() {
        return Stream.concat(
                Stream.of(WithOrder.values()), Stream.of(WithoutOrder.values()));
    }

    @ParameterizedTest
    @EnumSource
    void everyVehicleTypeIsKept(VehicleType vehicleType) {
        IncidentReport sample = StoredIncidents.report(WithOrder.BREAKDOWN);
        ReportedVehicle vehicle =
                new ReportedVehicle(sample.vehicle().vehicleId(), vehicleType, sample.vehicle().zoneId());
        Incident incident = Open.from(new IncidentReport(
                INCIDENT_ID, vehicle, sample.userId(), sample.type(), sample.description(), sample.location(),
                sample.reportedAt(), sample.correlationId()));
        assertEquals(incident, storedAndRead(incident));
    }

    @Test
    void theLocationIsKeptExactlyOrStaysAbsent() {
        Stream<Optional<Location>> locations =
                Stream.concat(StoredIncidents.LOCATIONS.stream().map(Optional::of), Stream.of(Optional.empty()));
        locations.forEach(location -> {
            Incident incident = Open.from(StoredIncidents.report(WithOrder.BREAKDOWN, location));
            assertEquals(incident, storedAndRead(incident));
        });
    }

    @Test
    void theIndexPositionsUseMillisecondsAndTheCurrentState() {
        Incident incident = Open.from(StoredIncidents.report(WithOrder.BREAKDOWN));
        var values = IncidentItem.of(incident).item().values();
        assertEquals(AttributeValue.fromS("STATUS#OPEN"), values.get("gsi1pk"));
        assertEquals(AttributeValue.fromS("2026-11-15T10:30:00.000Z#inc-0089"), values.get("gsi1sk"));
        assertEquals(AttributeValue.fromS("USER#usr-0007"), values.get("gsi2pk"));
        assertEquals(values.get("gsi1sk"), values.get("gsi2sk"));
    }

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

    private static Incident storedAndRead(Incident incident) {
        return new IncidentItem(new Item(IncidentItem.of(incident).item().values())).toIncident();
    }

    private static String nameOf(Object value) {
        return value.getClass().getSimpleName();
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
