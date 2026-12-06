package com.urbanmove.telemetrysim.application;

import static org.junit.jupiter.api.Assertions.*;

import com.urbanmove.telemetrysim.domain.BatteryCellFailure;
import com.urbanmove.telemetrysim.domain.Location;
import com.urbanmove.telemetrysim.domain.ObservedVehicle;
import com.urbanmove.telemetrysim.domain.Reading;
import com.urbanmove.telemetrysim.domain.SimulatedVehicle;
import com.urbanmove.telemetrysim.domain.VehicleType;
import com.urbanmove.telemetrysim.domain.ZoneArea;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Un paso de la simulación: una lectura por vehículo, anomalías y recarga tras el taller. */
class RunTickUseCaseTest {
    private static final ZoneArea TRIANA = new ZoneArea("triana", new Location(28.1037, -15.4166), 450);
    private final List<List<Reading>> sent = new ArrayList<>();
    private final Map<String, ObservedVehicle> known = new HashMap<>();

    private List<SimulatedVehicle> fleet(int size) {
        List<SimulatedVehicle> fleet = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            fleet.add(new SimulatedVehicle("veh-" + i, VehicleType.SCOOTER, TRIANA, TRIANA.center(), 50, 0));
        }
        return fleet;
    }

    private RunTickUseCase useCase(List<SimulatedVehicle> fleet, double anomalyRate) {
        return new RunTickUseCase(fleet, Map.of("triana", TRIANA), readings -> {
            sent.add(readings);
            return Map.of("APPLIED", readings.size());
        }, zones -> Map.copyOf(known), List.of(new BatteryCellFailure(anomalyRate)),
                new SimulationSettings(Duration.ofMinutes(10), 1.0), new Random(3),
                Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void everyVehicleSendsOneReadingPerTick() {
        TickReport report = useCase(fleet(5), 0).execute();

        assertEquals(5, sent.get(0).size());
        assertEquals(1, report.tick());
        assertEquals(Map.of("APPLIED", 5), report.outcomes());
        assertTrue(sent.get(0).stream().allMatch(r -> r.batteryLevel() < 50), "todos circulan con ridingShare = 1");
    }

    @Test
    void anomaliesAreCounted() {
        assertEquals(4, useCase(fleet(4), 1).execute().anomalies());
    }

    @Test
    void aVehicleBackFromTheWorkshopIsRecharged() {
        List<SimulatedVehicle> fleet = fleet(2);
        RunTickUseCase tick = useCase(fleet, 0);
        known.put("veh-0", serviced("2026-11-01T00:00:00Z"));
        tick.execute();

        known.put("veh-0", serviced("2026-11-20T09:00:00Z"));
        TickReport report = tick.execute();

        assertEquals(1, report.recharged());
        assertTrue(sent.get(1).get(0).batteryLevel() > 95);
        assertTrue(sent.get(1).get(1).batteryLevel() < 50);
    }

    private static ObservedVehicle serviced(String at) {
        return new ObservedVehicle("veh-0", "triana", 50, null, 0, Instant.parse("2026-11-20T08:00:00Z"),
                Instant.parse(at));
    }

    @Test
    void theFirstTickResumesFromTelemetrySoTheOdometerNeverGoesBack() {
        known.put("veh-0", new ObservedVehicle("veh-0", "triana", 70, null, 900, Instant.parse("2026-11-20T08:00:00Z"),
                null));

        useCase(fleet(1), 0).execute();

        assertTrue(sent.get(0).get(0).odometerKm() > 900);
    }

    @Test
    void readingsAreStampedWithTheMomentTelemetryWasObserved() {
        Instant[] now = {Instant.parse("2026-11-20T10:00:00Z")};
        Clock clock = new Clock() {
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(ZoneId zone) {
                return this;
            }

            public Instant instant() {
                return now[0];
            }
        };
        RunTickUseCase tick = new RunTickUseCase(fleet(1), Map.of("triana", TRIANA), readings -> {
            sent.add(readings);
            return Map.of();
        }, zones -> {
            now[0] = now[0].plusSeconds(5);
            return Map.of();
        }, List.of(), new SimulationSettings(Duration.ofMinutes(10), 1.0), new Random(3), clock);

        tick.execute();

        assertEquals(Instant.parse("2026-11-20T10:00:00Z"), sent.get(0).get(0).recordedAt());
    }

    @Test
    void theSettingsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new SimulationSettings(Duration.ZERO, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new SimulationSettings(Duration.ofMinutes(1), 2));
    }
}
