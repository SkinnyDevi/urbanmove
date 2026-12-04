package com.urbanmove.history.domain;

import java.util.Optional;

/** Los 12 eventos de dominio suscritos en history-queue (history.yaml). */
public enum HistoryEventType {
    VehiclePurchased,
    VehicleReserved,
    ReservationCancelled,
    ReservationExpired,
    RideStarted,
    RideFinished,
    VehicleBatteryLow,
    VehicleWithdrawnForMaintenance,
    VehicleReturnedToService,
    RelocationOrderCreated,
    RelocationOrderCompleted,
    VehicleRetired;

    public static Optional<HistoryEventType> fromName(String name) {
        if (name == null || name.isBlank()) 
            return Optional.empty();
        
        for (HistoryEventType type : values()) 
            if (type.name().equals(name)) 
                return Optional.of(type);
            
        return Optional.empty();
    }
}
