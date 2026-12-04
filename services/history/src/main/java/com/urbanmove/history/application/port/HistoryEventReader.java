package com.urbanmove.history.application.port;

import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;

/** Consultas de solo lectura sobre la proyección histórica. */
public interface HistoryEventReader {
    HistoryPage search(HistoryQuery query);

    HistoryPage searchByVehicle(VehicleId vehicleId, HistoryQuery query);

    HistoryPage searchByUser(UserId userId, HistoryQuery query);

    boolean existsForVehicle(VehicleId vehicleId);

    boolean existsForUser(UserId userId);
}
