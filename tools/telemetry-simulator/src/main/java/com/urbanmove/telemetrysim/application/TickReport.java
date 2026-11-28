package com.urbanmove.telemetrysim.application;

import java.util.Map;

/** Resumen de un paso: lecturas enviadas, anomalías, recargas y resultados de telemetry. */
public record TickReport(int tick, int readings, int anomalies, int recharged, Map<String, Integer> outcomes) {
    public TickReport {
        outcomes = Map.copyOf(outcomes);
    }

    public String describe() {
        return "paso " + tick + ": " + readings + " lecturas, " + anomalies + " anomalías, " + recharged
                + " vuelven del taller cargados -> " + outcomes;
    }
}
