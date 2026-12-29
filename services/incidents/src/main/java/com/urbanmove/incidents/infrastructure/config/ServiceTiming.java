package com.urbanmove.incidents.infrastructure.config;

import com.urbanmove.incidents.infrastructure.aws.StartupWait;
import com.urbanmove.incidents.infrastructure.in.scheduling.SweepTiming;

/** Tiempos del arranque, de los barridos del relé y del cierre. */
record ServiceTiming(StartupWait startup, SweepTiming sweeps) {

    static ServiceTiming standard() {
        return new ServiceTiming(StartupWait.standard(), SweepTiming.standard());
    }
}
