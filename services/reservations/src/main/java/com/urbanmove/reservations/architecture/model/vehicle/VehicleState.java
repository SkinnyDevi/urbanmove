package com.urbanmove.reservations.architecture.model.vehicle;

import com.urbanmove.reservations.architecture.model.ParseResult;

/** Los 9 estados oficiales del ciclo de vida de un vehículo (`AGENTS.md` §3.4). */
public enum VehicleState {
    AVAILABLE,
    RESERVED,
    IN_USE,
    LOW_BATTERY,
    WITHDRAWN,
    CHARGING,
    REPAIRING,
    READY_FOR_SERVICE,
    RETIRED;

    public static ParseResult<VehicleState> parse(String raw) {
        for (VehicleState state : values()) {
            if (state.name().equals(raw)) {
                return new ParseResult.Valid<>(state);
            }
        }
        return new ParseResult.Invalid<>("must be a valid vehicle state");
    }
}
