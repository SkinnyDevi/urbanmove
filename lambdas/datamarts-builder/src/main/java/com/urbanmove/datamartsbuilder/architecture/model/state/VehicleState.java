package com.urbanmove.datamartsbuilder.architecture.model.state;

/** Los 9 estados oficiales del ciclo de vida del vehículo (AGENTS.md §3.4). */
public enum VehicleState {
    AVAILABLE,
    RESERVED,
    IN_USE,
    LOW_BATTERY,
    WITHDRAWN,
    CHARGING,
    REPAIRING,
    READY_FOR_SERVICE,
    RETIRED
}
