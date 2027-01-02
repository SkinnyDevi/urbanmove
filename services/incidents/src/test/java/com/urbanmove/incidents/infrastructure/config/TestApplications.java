package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.in.scheduling.RelayScheduler.SweepTiming;
import java.time.Duration;

/** Arranque de la aplicación en tests de integración con barridos rápidos, sin tocar el código de producción. */
public final class TestApplications {

    private static final SweepTiming FAST_SWEEPS =
            new SweepTiming(Duration.ofMillis(50), SweepTiming.standard().closingWait());

    private TestApplications() {}

    public static IncidentsApplication startWithFastSweeps(ServiceConfig config) {
        return IncidentsApplication.start(
                config,
                IncidentsApplication.Connections.open(config),
                new IncidentsApplication.ServiceTiming(StartupWait.standard(), FAST_SWEEPS));
    }
}
