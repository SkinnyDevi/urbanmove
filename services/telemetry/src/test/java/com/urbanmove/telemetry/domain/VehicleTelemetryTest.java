package com.urbanmove.telemetry.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.telemetry.domain.event.VehicleBatteryLow;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Lecturas, alerta de batería con histéresis y contadores de uso desde el último mantenimiento. */
class VehicleTelemetryTest {
    private static final BatteryPolicy POLICY = BatteryPolicy.withThreshold(15);
    private static final Instant T0 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Location PLACE = new Location(28.1, -15.4);

    private final VehicleTelemetry vehicle = VehicleTelemetry.register(new VehicleId("veh-0042"), VehicleType.SCOOTER,
            new ZoneId("tafira"));

    private static Reading reading(int minute, int battery, double km) {
        return new Reading(new VehicleId("veh-0042"), T0.plusSeconds(minute * 60L), battery, PLACE, km);
    }

    @Test
    void aReadingUpdatesTheLastKnownState() {
        assertEquals(ReadingOutcome.APPLIED, vehicle.record(reading(1, 80, 120.5), POLICY));

        VehicleTelemetry.Snapshot s = vehicle.snapshot();
        assertEquals(80, s.batteryLevel());
        assertEquals(PLACE, s.location());
        assertEquals(120.5, s.odometerKm());
        assertTrue(vehicle.pullDomainEvents().isEmpty());
    }

    @Test
    void crossingTheThresholdPublishesVehicleBatteryLowOnlyOnce() {
        vehicle.record(reading(1, 20, 1), POLICY);

        assertEquals(ReadingOutcome.BATTERY_LOW_REPORTED, vehicle.record(reading(2, 12, 2), POLICY));
        VehicleBatteryLow event = assertInstanceOf(VehicleBatteryLow.class, vehicle.pullDomainEvents().get(0));
        assertEquals(12, event.batteryLevel());
        assertEquals(15, event.threshold());
        assertEquals("tafira", event.zoneId().value());

        assertEquals(ReadingOutcome.APPLIED, vehicle.record(reading(3, 8, 3), POLICY), "sin repetir la alerta");
        assertTrue(vehicle.pullDomainEvents().isEmpty());
        assertEquals(BatteryAlert.LOW_REPORTED, vehicle.snapshot().batteryAlert());
    }

    @Test
    void theAlertIsRearmedOnlyWhenTheBatteryReallyRecovers() {
        vehicle.record(reading(1, 10, 1), POLICY);
        vehicle.pullDomainEvents();

        vehicle.record(reading(2, 20, 1), POLICY);
        assertEquals(BatteryAlert.LOW_REPORTED, vehicle.snapshot().batteryAlert(), "20 < umbral + 10");
        vehicle.record(reading(3, 25, 1), POLICY);
        assertEquals(BatteryAlert.NORMAL, vehicle.snapshot().batteryAlert());
        assertEquals(ReadingOutcome.BATTERY_LOW_REPORTED, vehicle.record(reading(4, 9, 2), POLICY));
    }

    @Test
    void oldOrRepeatedReadingsAreIgnored() {
        vehicle.record(reading(5, 50, 10), POLICY);

        assertEquals(ReadingOutcome.OUT_OF_ORDER, vehicle.record(reading(5, 5, 11), POLICY));
        assertEquals(ReadingOutcome.OUT_OF_ORDER, vehicle.record(reading(4, 5, 11), POLICY));
        assertEquals(50, vehicle.snapshot().batteryLevel());
        assertTrue(vehicle.pullDomainEvents().isEmpty());
    }

    @Test
    void theOdometerCannotGoBack() {
        vehicle.record(reading(1, 50, 100), POLICY);

        assertEquals(ReadingOutcome.INVALID_ODOMETER, vehicle.record(reading(2, 50, 99.9), POLICY));
        assertEquals(100, vehicle.snapshot().odometerKm());
    }

    @Test
    void ridesAndKilometresCountSinceTheLastService() {
        vehicle.record(reading(1, 90, 100), POLICY);
        vehicle.finishRide(new ZoneId("triana"));
        vehicle.finishRide(new ZoneId("vegueta"));
        vehicle.record(reading(2, 70, 112.5), POLICY);

        assertEquals(2, vehicle.snapshot().ridesSinceService());
        assertEquals(112.5, vehicle.kmSinceService());
        assertEquals("vegueta", vehicle.snapshot().zoneId().value());

        vehicle.returnToService(new ZoneId("tafira"), T0.plusSeconds(3600));
        assertEquals(0, vehicle.snapshot().ridesSinceService());
        assertEquals(0, vehicle.kmSinceService());
        assertEquals(T0.plusSeconds(3600), vehicle.snapshot().lastServiceAt());
    }

    @Test
    void comingBackFromTheWorkshopRearmsTheAlert() {
        vehicle.record(reading(1, 5, 1), POLICY);
        vehicle.pullDomainEvents();

        vehicle.returnToService(new ZoneId("tafira"), T0.plusSeconds(600));

        assertEquals(BatteryAlert.NORMAL, vehicle.snapshot().batteryAlert());
        assertEquals(ReadingOutcome.BATTERY_LOW_REPORTED, vehicle.record(reading(20, 7, 2), POLICY));
    }

    @Test
    void aReadingTakenBeforeTheLastServiceIsIgnored() {
        vehicle.record(reading(1, 20, 1), POLICY);
        vehicle.returnToService(new ZoneId("tafira"), T0.plusSeconds(600));

        assertEquals(ReadingOutcome.OUT_OF_ORDER, vehicle.record(reading(9, 5, 2), POLICY));
        assertEquals(ReadingOutcome.OUT_OF_ORDER, vehicle.record(reading(10, 5, 2), POLICY));
        assertTrue(vehicle.pullDomainEvents().isEmpty(), "sin orden falsa tras volver del taller");
        assertEquals(20, vehicle.snapshot().batteryLevel());
        assertEquals(ReadingOutcome.APPLIED, vehicle.record(reading(11, 100, 2), POLICY));
    }

    @Test
    void invalidValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> reading(1, 101, 1));
        assertThrows(IllegalArgumentException.class, () -> reading(1, 50, -1));
        assertThrows(IllegalArgumentException.class, () -> new Location(91, 0));
        assertThrows(IllegalArgumentException.class, () -> BatteryPolicy.withThreshold(0));
    }
}
