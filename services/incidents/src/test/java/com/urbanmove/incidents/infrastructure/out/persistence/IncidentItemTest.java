package com.urbanmove.incidents.infrastructure.out.persistence;

import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;
import static com.urbanmove.incidents.architecture.TransitionTable.concreteTypes;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.incidents.architecture.model.incident.ActiveIncident.Open;
import com.urbanmove.incidents.architecture.model.incident.Handling;
import com.urbanmove.incidents.architecture.model.incident.Incident.Rejected;
import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentReport;
import com.urbanmove.incidents.architecture.model.incident.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay;
import com.urbanmove.incidents.architecture.model.vehicle.ReportedVehicle;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleType;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Ida y vuelta de la incidencia completa por su elemento guardado. */
class IncidentItemTest {

    private static final Set<String> IMPOSSIBLE = Set.of("Resolved with Queued", "Rejected with Queued");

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
                Stream.of(IncidentType.WithOrder.values()), Stream.of(IncidentType.WithoutOrder.values()));
    }

    @ParameterizedTest
    @EnumSource
    void everyVehicleTypeIsKept(VehicleType vehicleType) {
        IncidentReport sample = StoredIncidents.report(IncidentType.WithOrder.BREAKDOWN);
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
            Incident incident = Open.from(StoredIncidents.report(IncidentType.WithOrder.BREAKDOWN, location));
            assertEquals(incident, storedAndRead(incident));
        });
    }

    @Test
    void theIndexPositionsUseMillisecondsAndTheCurrentState() {
        Incident incident = Open.from(StoredIncidents.report(IncidentType.WithOrder.BREAKDOWN));
        var values = IncidentItem.of(incident).item().values();
        assertEquals(AttributeValue.fromS("STATUS#OPEN"), values.get("gsi1pk"));
        assertEquals(AttributeValue.fromS("2026-11-15T10:30:00.000Z#inc-0089"), values.get("gsi1sk"));
        assertEquals(AttributeValue.fromS("USER#usr-0007"), values.get("gsi2pk"));
        assertEquals(values.get("gsi1sk"), values.get("gsi2sk"));
    }

    private static Incident storedAndRead(Incident incident) {
        return new IncidentItem(new Item(IncidentItem.of(incident).item().values())).toIncident();
    }

    private static String nameOf(Object value) {
        return value.getClass().getSimpleName();
    }
}
