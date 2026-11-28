package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.application.port.FleetSeedSource;
import com.urbanmove.telemetry.application.port.TelemetryEventWriter;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Caso de uso: cargar la flota inicial al arrancar sin pisar vehículos existentes. */
public final class SeedFleetUseCase {
    private static final Logger log = LoggerFactory.getLogger(SeedFleetUseCase.class);

    private final FleetSeedSource source;
    private final TelemetryEventWriter writer;

    public SeedFleetUseCase(FleetSeedSource source, TelemetryEventWriter writer) {
        this.source = Objects.requireNonNull(source);
        this.writer = Objects.requireNonNull(writer);
    }

    public int execute() {
        List<TelemetryEvent.Purchased> fleet = source.load();
        int created = 0;
        for (TelemetryEvent.Purchased p : fleet) {
            if (writer.registerIfAbsent(VehicleTelemetry.register(p.vehicleId(), p.vehicleType(), p.initialZone()))) {
                created++;
            }
        }
        log.atInfo().addKeyValue("vehiclesInSeed", fleet.size()).addKeyValue("vehiclesCreated", created)
                .log("Fleet seed applied");
        return created;
    }
}
