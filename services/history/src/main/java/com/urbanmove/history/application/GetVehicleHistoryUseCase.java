package com.urbanmove.history.application;

import java.util.Objects;

import com.urbanmove.history.application.port.HistoryEventReader;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.domain.VehicleId;

/** Caso de uso: línea temporal de eventos de un vehículo. */
public final class GetVehicleHistoryUseCase {
    private final HistoryEventReader reader;

    public GetVehicleHistoryUseCase(HistoryEventReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    public HistoryPage execute(VehicleId vehicleId, HistoryQuery query) {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
