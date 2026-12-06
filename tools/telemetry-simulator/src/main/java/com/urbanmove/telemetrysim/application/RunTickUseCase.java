package com.urbanmove.telemetrysim.application;

import com.urbanmove.telemetrysim.application.port.FleetObserver;
import com.urbanmove.telemetrysim.application.port.TelemetrySink;
import com.urbanmove.telemetrysim.domain.Anomaly;
import com.urbanmove.telemetrysim.domain.ObservedVehicle;
import com.urbanmove.telemetrysim.domain.Reading;
import com.urbanmove.telemetrysim.domain.SimulatedVehicle;
import com.urbanmove.telemetrysim.domain.ZoneArea;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.random.RandomGenerator;

/** Caso de uso: avanzar la flota un paso y enviar a telemetry una lectura por vehículo, fechada al sincronizar. */
public final class RunTickUseCase {
    private final List<SimulatedVehicle> fleet;
    private final Map<String, ZoneArea> zones;
    private final TelemetrySink sink;
    private final FleetObserver observer;
    private final List<Anomaly> anomalies;
    private final SimulationSettings settings;
    private final RandomGenerator random;
    private final Clock clock;
    private int tick;

    public RunTickUseCase(List<SimulatedVehicle> fleet, Map<String, ZoneArea> zones, TelemetrySink sink,
                          FleetObserver observer, List<Anomaly> anomalies, SimulationSettings settings,
                          RandomGenerator random, Clock clock) {
        this.fleet = List.copyOf(fleet);
        this.zones = Map.copyOf(zones);
        this.sink = Objects.requireNonNull(sink);
        this.observer = Objects.requireNonNull(observer);
        this.anomalies = List.copyOf(anomalies);
        this.settings = Objects.requireNonNull(settings);
        this.random = Objects.requireNonNull(random);
        this.clock = Objects.requireNonNull(clock);
    }

    public TickReport execute() {
        Instant syncedAt = clock.instant();
        int recharged = syncWithTelemetry(tick == 0);
        tick++;
        int struck = 0;
        List<Reading> readings = new ArrayList<>();
        for (SimulatedVehicle vehicle : fleet) {
            if (random.nextDouble() < settings.ridingShare()) {
                vehicle.ride(settings.simulatedTimePerTick(), random);
            } else {
                vehicle.idle(settings.simulatedTimePerTick());
            }
            for (Anomaly anomaly : anomalies) {
                if (anomaly.strike(vehicle, random)) {
                    struck++;
                }
            }
            readings.add(vehicle.read(syncedAt));
        }
        return new TickReport(tick, readings.size(), struck, recharged, sink.send(readings));
    }

    private int syncWithTelemetry(boolean firstTime) {
        Map<String, ObservedVehicle> observed = observer.observe(zones.keySet());
        int recharged = 0;
        for (SimulatedVehicle vehicle : fleet) {
            ObservedVehicle known = observed.get(vehicle.vehicleId());
            ZoneArea zone = known == null ? null : zones.get(known.zoneId());
            if (zone == null) {
                continue;
            }
            if (firstTime) {
                vehicle.resume(known, zone, random);
            } else if (vehicle.follow(known, zone, random)) {
                recharged++;
            }
        }
        return recharged;
    }
}
