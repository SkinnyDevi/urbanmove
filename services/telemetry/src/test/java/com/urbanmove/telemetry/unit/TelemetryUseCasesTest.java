package com.urbanmove.telemetry.unit;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.telemetry.application.ApplyTelemetryEventUseCase;
import com.urbanmove.telemetry.application.ConcurrentUpdateException;
import com.urbanmove.telemetry.application.EventMetadata;
import com.urbanmove.telemetry.application.EventOutcome;
import com.urbanmove.telemetry.application.IncomingEvent;
import com.urbanmove.telemetry.application.ReadingResult;
import com.urbanmove.telemetry.application.RecordReadingsUseCase;
import com.urbanmove.telemetry.application.SeedFleetUseCase;
import com.urbanmove.telemetry.application.TelemetryEvent;
import com.urbanmove.telemetry.application.UnknownVehicleException;
import com.urbanmove.telemetry.application.port.OutgoingEvent;
import com.urbanmove.telemetry.domain.BatteryPolicy;
import com.urbanmove.telemetry.domain.Location;
import com.urbanmove.telemetry.domain.Reading;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import com.urbanmove.telemetry.domain.VehicleType;
import com.urbanmove.telemetry.domain.ZoneId;
import com.urbanmove.telemetry.domain.event.VehicleBatteryLow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Casos de uso de telemetry: lotes de lecturas, eventos del bus, idempotencia y concurrencia. */
class TelemetryUseCasesTest {
    private static final VehicleId VEHICLE = new VehicleId("veh-0042");
    private static final Instant T0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final String CORRELATION = "c9a8b7d6-0000-4000-8000-000000000001";

    private InMemoryTelemetryStore store;
    private ApplyTelemetryEventUseCase apply;
    private RecordReadingsUseCase record;
    private final List<OutgoingEvent> dispatched = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = new InMemoryTelemetryStore();
        apply = new ApplyTelemetryEventUseCase(store, store, store);
        record = new RecordReadingsUseCase(store, store, dispatched::addAll, BatteryPolicy.withThreshold(15),
                UUID::randomUUID);
        apply.execute(event(new TelemetryEvent.Purchased(VEHICLE, VehicleType.SCOOTER, new ZoneId("tafira"))));
    }

    private static IncomingEvent event(TelemetryEvent event) {
        return new IncomingEvent(new EventMetadata(UUID.randomUUID(), event.getClass().getSimpleName(), CORRELATION,
                T0), event);
    }

    private static Reading reading(VehicleId id, int minute, int battery) {
        return new Reading(id, T0.plusSeconds(minute * 60L), battery, new Location(28.1, -15.4), minute);
    }

    private VehicleTelemetry vehicle() {
        return store.findById(VEHICLE).orElseThrow();
    }

    @Test
    void eachReadingOfTheBatchHasItsOwnOutcome() {
        List<ReadingResult> results = record.execute(List.of(reading(VEHICLE, 1, 50), reading(VEHICLE, 1, 40),
                reading(new VehicleId("veh-9999"), 1, 50), reading(VEHICLE, 2, 10)), CORRELATION);

        assertEquals(List.of("APPLIED", "OUT_OF_ORDER", "UNKNOWN_VEHICLE", "BATTERY_LOW_REPORTED"),
                results.stream().map(ReadingResult::outcome).toList());
        VehicleBatteryLow event = assertInstanceOf(VehicleBatteryLow.class, dispatched.get(0).event());
        assertEquals(10, event.batteryLevel());
        assertEquals(CORRELATION, dispatched.get(0).correlationId());
        assertEquals(1, store.outbox.size(), "la alerta se guarda en la bandeja de salida");
    }

    @Test
    void resendingTheSameBatchChangesNothing() {
        List<Reading> batch = List.of(reading(VEHICLE, 1, 50), reading(VEHICLE, 2, 10));
        record.execute(batch, CORRELATION);

        List<ReadingResult> again = record.execute(batch, CORRELATION);

        assertTrue(again.stream().allMatch(r -> r.outcome().equals("OUT_OF_ORDER")));
        assertEquals(1, dispatched.size(), "no se repite VehicleBatteryLow");
    }

    @Test
    void aConcurrentChangeIsRetried() {
        store.conflictsToSimulate = 2;

        assertEquals("APPLIED", record.execute(List.of(reading(VEHICLE, 1, 50)), CORRELATION).get(0).outcome());
    }

    @Test
    void tooManyConcurrentChangesFail() {
        store.conflictsToSimulate = 3;

        assertThrows(ConcurrentUpdateException.class, () -> record.execute(List.of(reading(VEHICLE, 1, 50)), CORRELATION));
    }

    @Test
    void ridesRelocationsAndServiceUpdateTheVehicle() {
        apply.execute(event(new TelemetryEvent.RideFinished(VEHICLE, new ZoneId("triana"))));
        assertEquals("triana", vehicle().snapshot().zoneId().value());
        assertEquals(1, vehicle().snapshot().ridesSinceService());

        apply.execute(event(new TelemetryEvent.Relocated(List.of(VEHICLE), new ZoneId("vegueta"))));
        assertEquals("vegueta", vehicle().snapshot().zoneId().value());

        apply.execute(event(new TelemetryEvent.ReturnedToService(VEHICLE, new ZoneId("tafira"))));
        assertEquals(0, vehicle().snapshot().ridesSinceService());
        assertEquals(T0, vehicle().snapshot().lastServiceAt(), "la hora del evento, no la del consumidor");
    }

    @Test
    void aRepeatedEventIsIgnored() {
        IncomingEvent ride = event(new TelemetryEvent.RideFinished(VEHICLE, new ZoneId("triana")));
        apply.execute(ride);

        assertEquals(EventOutcome.DUPLICATE, apply.execute(ride));
        assertEquals(1, vehicle().snapshot().ridesSinceService());
    }

    @Test
    void anEventForAnUnknownVehicleFailsSoSqsRetriesIt() {
        IncomingEvent ride = event(new TelemetryEvent.RideFinished(new VehicleId("veh-9999"), new ZoneId("triana")));

        assertThrows(UnknownVehicleException.class, () -> apply.execute(ride));
        assertFalse(store.isProcessed(ride.metadata().eventId()));
    }

    @Test
    void aSecondPurchaseChangesNothing() {
        apply.execute(event(new TelemetryEvent.RideFinished(VEHICLE, new ZoneId("triana"))));

        apply.execute(event(new TelemetryEvent.Purchased(VEHICLE, VehicleType.SCOOTER, new ZoneId("tafira"))));

        assertEquals("triana", vehicle().snapshot().zoneId().value());
    }

    @Test
    void theSeedDoesNotOverwriteExistingVehicles() {
        SeedFleetUseCase seed = new SeedFleetUseCase(() -> List.of(
                new TelemetryEvent.Purchased(VEHICLE, VehicleType.SCOOTER, new ZoneId("triana")),
                new TelemetryEvent.Purchased(new VehicleId("veh-0043"), VehicleType.BIKE, new ZoneId("triana"))), store);

        assertEquals(1, seed.execute());
        assertEquals("tafira", vehicle().snapshot().zoneId().value());
    }
}
