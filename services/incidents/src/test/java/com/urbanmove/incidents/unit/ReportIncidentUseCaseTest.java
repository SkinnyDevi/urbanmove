package com.urbanmove.incidents.unit;

import static com.urbanmove.incidents.unit.IncidentSamples.ADMIN;
import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.ORDER_ID;
import static com.urbanmove.incidents.unit.IncidentSamples.OTHER_USER;
import static com.urbanmove.incidents.unit.IncidentSamples.T0;
import static com.urbanmove.incidents.unit.IncidentSamples.TECHNICIAN;
import static com.urbanmove.incidents.unit.IncidentSamples.USER;
import static com.urbanmove.incidents.unit.IncidentSamples.VEHICLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.access.Role;
import com.urbanmove.incidents.architecture.model.access.RoleSet;
import com.urbanmove.incidents.architecture.model.access.ServiceId;
import com.urbanmove.incidents.architecture.model.access.caller.Caller;
import com.urbanmove.incidents.architecture.model.access.caller.ServiceCaller;
import com.urbanmove.incidents.architecture.model.incident.IncidentDescription;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import com.urbanmove.incidents.architecture.model.incident.Location;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Incident;
import com.urbanmove.incidents.architecture.model.incident.lifecycle.Open;
import com.urbanmove.incidents.architecture.model.incident.type.IncidentType;
import com.urbanmove.incidents.architecture.model.incident.type.WithOrder;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Linked;
import com.urbanmove.incidents.architecture.model.vehicle.VehicleId;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident.Command;
import com.urbanmove.incidents.architecture.ports.in.incident.ReportIncident.Outcome;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog;
import com.urbanmove.incidents.architecture.ports.out.availability.VehicleCatalog.VehicleLookup;
import com.urbanmove.incidents.architecture.usecases.IdempotentRequest;
import com.urbanmove.incidents.architecture.usecases.incident.ReportIncidentUseCase;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Reporte de incidencias: permisos, idempotencia, `availability` y choques al escribir. */
class ReportIncidentUseCaseTest {

    private static final UUID KEY = UUID.randomUUID();
    private static final Command COMMAND = command(USER, WithOrder.BREAKDOWN, "Loose cable.");

    private final InMemoryIncidentStore store = new InMemoryIncidentStore();
    private final FakeVehicleCatalog vehicles = new FakeVehicleCatalog();
    private final AtomicInteger ids = new AtomicInteger();
    private final ReportIncidentUseCase report = new ReportIncidentUseCase(
            store, store, store, vehicles, new MutableClock(T0),
            () -> new IncidentId("inc-" + ids.incrementAndGet()));

    @Test
    void reportingStoresAnOpenIncidentWithTheVehicleData() {
        Incident incident = assertInstanceOf(Outcome.Reported.class, report.execute(COMMAND)).incident();
        assertEquals(store.only(), incident);
        assertEquals(Open.from(incident.report()), incident);
        assertEquals(VEHICLE, incident.report().vehicle());
        assertEquals(USER.userId(), incident.report().userId());
        assertEquals(COMMAND.type(), incident.report().type());
        assertEquals(COMMAND.description(), incident.report().description());
        assertEquals(COMMAND.location(), incident.report().location());
        assertEquals(T0, incident.report().reportedAt());
        assertEquals(CORRELATION_ID, incident.report().correlationId());
    }

    @Test
    void repeatingTheRequestReturnsTheCurrentIncidentWithoutCallingAvailability() {
        report.execute(COMMAND);
        Incident linked = store.only().withRelay(new Linked(ORDER_ID, 1));
        store.put(linked);
        Command repeated = new Command(
                USER, COMMAND.vehicleId(), COMMAND.type(), COMMAND.description(), COMMAND.location(), KEY,
                UUID.randomUUID());
        assertEquals(new Outcome.Replayed(linked), report.execute(repeated));
        assertEquals(1, vehicles.calls());
    }

    @ParameterizedTest
    @MethodSource
    void theKeyCannotBeReusedWithOtherContent(Command other) {
        report.execute(COMMAND);
        assertEquals(new Outcome.IdempotencyKeyReused(), report.execute(other));
        assertEquals(1, vehicles.calls());
    }

    private static Stream<Command> theKeyCannotBeReusedWithOtherContent() {
        return Stream.of(
                command(OTHER_USER, WithOrder.BREAKDOWN, "Loose cable."),
                command(USER, WithOrder.VANDALISM, "Loose cable."),
                command(USER, WithOrder.BREAKDOWN, "Broken lock."),
                new Command(
                        USER, COMMAND.vehicleId(), COMMAND.type(), COMMAND.description(),
                        Optional.of(new Location(28.0725, -15.4515)), KEY, CORRELATION_ID),
                new Command(
                        USER, new VehicleId("veh-0043"), COMMAND.type(), COMMAND.description(),
                        COMMAND.location(), KEY, CORRELATION_ID));
    }

    @Test
    void onlyHumanUsersCanReport() {
        Caller service = new ServiceCaller(new ServiceId("svc-incidents"), RoleSet.of(Role.USER, Role.ADMIN));
        for (Caller caller : new Caller[] {TECHNICIAN, ADMIN, service}) {
            Command command = command(caller, WithOrder.BREAKDOWN, "Loose cable.");
            assertEquals(new Outcome.Forbidden(), report.execute(command));
        }
        assertEquals(0, vehicles.calls());
        assertTrue(store.isEmpty());
    }

    @Test
    void anUnknownVehicleIsNotStored() {
        vehicles.replyWith(new VehicleLookup.NotFound());
        assertEquals(new Outcome.VehicleNotFound(COMMAND.vehicleId()), report.execute(COMMAND));
        assertTrue(store.isEmpty());
    }

    @Test
    void theSameKeyWorksOnceAvailabilityRecovers() {
        vehicles.replyWith(new VehicleLookup.Unavailable());
        assertEquals(new Outcome.AvailabilityUnavailable(), report.execute(COMMAND));
        assertTrue(store.isEmpty());
        vehicles.replyWith(new VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId()));
        assertInstanceOf(Outcome.Reported.class, report.execute(COMMAND));
    }

    @Test
    void theLoserOfTwoIdenticalRequestsIsAReplay() {
        store.beforeNextWrite(() -> report.execute(COMMAND));
        Outcome outcome = report.execute(COMMAND);
        assertEquals(new Outcome.Replayed(store.only()), outcome);
    }

    @Test
    void simultaneousIdenticalRequestsCreateOneIncident() throws Exception {
        List<Outcome> replays = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<Outcome> request = () -> report.execute(COMMAND);
            for (Future<Outcome> outcome : executor.invokeAll(Collections.nCopies(20, request))) {
                replays.add(outcome.get());
            }
        }
        assertTrue(replays.remove(new Outcome.Reported(store.only())));
        assertEquals(Collections.nCopies(19, new Outcome.Replayed(store.only())), replays);
    }

    @Test
    void aTransientConflictIsRetriedAtMostFiveTimes() {
        store.failNextWrites(4);
        assertInstanceOf(Outcome.Reported.class, report.execute(COMMAND));
        store.failNextWrites(5);
        Command another = new Command(
                USER, COMMAND.vehicleId(), COMMAND.type(), COMMAND.description(), Optional.empty(),
                UUID.randomUUID(), CORRELATION_ID);
        assertEquals(new Outcome.ConcurrentConflict(), report.execute(another));
    }

    private static Command command(Caller caller, IncidentType type, String description) {
        return new Command(
                caller, VEHICLE.vehicleId(), type, new IncidentDescription(description),
                Optional.of(new Location(28.0725, -15.4514)), KEY, CORRELATION_ID);
    }

    /** Huella de una petición idempotente. */
    @Nested
    class RequestFingerprint {

        private static final UUID FIXED_KEY = UUID.fromString("00000000-0000-4000-8000-000000000001");

        @Test
        void theSameContentGivesTheSameFingerprint() {
            assertEquals(
                    IdempotentRequest.of(FIXED_KEY, "REJECT", "a", "b"),
                    IdempotentRequest.of(FIXED_KEY, "REJECT", "a", "b"));
        }

        @Test
        void theFingerprintIsTheHashOfEveryFieldWithItsLength() {
            assertEquals(
                    "661bd5710edc4a16fbe2037dc94fd39cb0237f960ea7de61e5e77b6b773f1ab1",
                    fingerprint("START", "usr-1"));
        }

        @Test
        void movingTextBetweenFieldsChangesTheFingerprint() {
            String original = fingerprint("REJECT", "ab", "c");
            assertNotEquals(original, fingerprint("REJECT", "a", "bc"));
            assertNotEquals(original, fingerprint("REJECTab", "c"));
            assertNotEquals(original, fingerprint("REJECT", "ab", "c", ""));
            assertNotEquals(fingerprint("REJECT", "a1:b"), fingerprint("REJECT", "a", "b"));
        }

        private static String fingerprint(String operation, String... fields) {
            return IdempotentRequest.of(FIXED_KEY, operation, fields).fingerprint();
        }
    }

    /** `availability` de prueba: responde siempre lo mismo y cuenta las consultas. */
    private static final class FakeVehicleCatalog implements VehicleCatalog {

        private final AtomicInteger calls = new AtomicInteger();
        private volatile VehicleLookup reply = new VehicleLookup.Found(VEHICLE.type(), VEHICLE.zoneId());

        void replyWith(VehicleLookup newReply) {
            reply = newReply;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public VehicleLookup find(VehicleId vehicleId) {
            calls.incrementAndGet();
            return reply;
        }
    }
}
