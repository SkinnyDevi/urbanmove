package com.urbanmove.telemetrysim.application.port;

import com.urbanmove.telemetrysim.domain.Reading;
import java.util.List;
import java.util.Map;

/** Destino de las lecturas (el servicio telemetry); devuelve cuántas hubo de cada resultado. */
public interface TelemetrySink {
    Map<String, Integer> send(List<Reading> readings);
}
