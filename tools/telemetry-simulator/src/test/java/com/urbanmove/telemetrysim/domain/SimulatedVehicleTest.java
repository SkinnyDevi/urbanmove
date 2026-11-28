package com.urbanmove.telemetrysim.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** El vehículo simulado gasta batería al circular, no sale de su zona y vuelve cargado del taller. */
class SimulatedVehicleTest {
    private static final ZoneArea TAFIRA = new ZoneArea("tafira", new Location(28.0716, -15.4537), 600);
    private final Random random = new Random(7);

    private SimulatedVehicle scooter(double battery) {
        return new SimulatedVehicle("veh-0042", VehicleType.SCOOTER, TAFIRA, TAFIRA.center(), battery, 100);
    }

    @Test
    void ridingTenMinutesUsesBatteryAndAddsKilometres() {
        SimulatedVehicle vehicle = scooter(80);

        vehicle.ride(Duration.ofMinutes(10), random);

        Reading reading = vehicle.read(Instant.EPOCH);
        assertEquals(103.0, reading.odometerKm(), 0.001, "18 km/h durante 10 min");
        assertEquals(76.4, vehicle.battery(), 0.001, "1,2 puntos por km");
    }

    @Test
    void aBikeUsesLessBatteryThanAScooter() {
        SimulatedVehicle bike = new SimulatedVehicle("veh-0001", VehicleType.BIKE, TAFIRA, TAFIRA.center(), 80, 0);
        bike.ride(Duration.ofMinutes(10), random);

        assertTrue(bike.battery() > 76.4);
    }

    @Test
    void theVehicleNeverLeavesItsZone() {
        SimulatedVehicle vehicle = scooter(100);
        for (int i = 0; i < 200; i++) {
            vehicle.ride(Duration.ofMinutes(10), random);
            vehicle.drain(-10);
            assertTrue(TAFIRA.contains(vehicle.read(Instant.EPOCH).location()));
        }
    }

    @Test
    void theBatteryStaysBetweenZeroAndOneHundred() {
        SimulatedVehicle vehicle = scooter(5);

        vehicle.drain(50);
        assertEquals(0, vehicle.battery());
        vehicle.ride(Duration.ofMinutes(10), random);
        assertEquals(100.0, vehicle.read(Instant.EPOCH).odometerKm(), "sin batería no circula");
    }

    private static final ZoneArea TRIANA = new ZoneArea("triana", new Location(28.1037, -15.4166), 450);

    private static ObservedVehicle observed(String zone, Integer battery, double km, String lastReading, String lastService) {
        return new ObservedVehicle("veh-0042", zone, battery, null, km,
                lastReading == null ? null : Instant.parse(lastReading), lastService == null ? null : Instant.parse(lastService));
    }

    @Test
    void itResumesFromWhatTelemetryKnows() {
        SimulatedVehicle vehicle = scooter(90);

        vehicle.resume(observed("triana", 23, 640.5, "2026-11-20T10:00:00Z", null), TRIANA, random);

        assertEquals(23, vehicle.battery());
        assertEquals("triana", vehicle.zoneId());
        assertEquals(640.5, vehicle.read(Instant.EPOCH).odometerKm(), "nunca por debajo de lo que ya tiene telemetry");
    }

    @Test
    void aVehicleServicedBeforeTheSimulatorStartedResumesCharged() {
        SimulatedVehicle vehicle = scooter(90);

        vehicle.resume(observed("tafira", 0, 10, "2026-11-20T10:00:00Z", "2026-11-20T11:00:00Z"), TAFIRA, random);

        assertEquals(100, vehicle.battery());
    }

    @Test
    void comingBackFromTheWorkshopWhileRunningRechargesTheBattery() {
        SimulatedVehicle vehicle = scooter(10);
        vehicle.resume(observed("tafira", 10, 0, "2026-11-20T10:00:00Z", "2026-11-01T00:00:00Z"), TAFIRA, random);

        assertFalse(vehicle.follow(observed("tafira", 10, 0, null, "2026-11-01T00:00:00Z"), TAFIRA, random));
        assertEquals(10, vehicle.battery());
        assertTrue(vehicle.follow(observed("tafira", 10, 0, null, "2026-11-20T12:00:00Z"), TAFIRA, random));
        assertEquals(100, vehicle.battery());
    }

    @Test
    void aRelocatedVehicleStartsRidingInItsNewZone() {
        SimulatedVehicle vehicle = scooter(50);

        vehicle.follow(observed("triana", 50, 0, null, null), TRIANA, random);
        vehicle.ride(Duration.ofMinutes(10), random);

        assertEquals("triana", vehicle.zoneId());
        assertTrue(TRIANA.contains(vehicle.read(Instant.EPOCH).location()));
    }

    @Test
    void aCellFailureDropsTheBatteryOnlyWithItsProbability() {
        SimulatedVehicle vehicle = scooter(100);

        assertFalse(new BatteryCellFailure(0).strike(vehicle, random));
        assertTrue(new BatteryCellFailure(1).strike(vehicle, random));
        assertTrue(vehicle.battery() <= 60 && vehicle.battery() >= 30);
        assertThrows(IllegalArgumentException.class, () -> new BatteryCellFailure(1.5));
    }
}
