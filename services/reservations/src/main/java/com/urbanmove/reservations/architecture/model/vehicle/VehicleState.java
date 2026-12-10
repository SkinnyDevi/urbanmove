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
        if (raw == null) {
            return new ParseResult.Invalid<>("must be a valid vehicle state");
        }
        return switch (raw) {
            case "AVAILABLE" -> new ParseResult.Valid<>(AVAILABLE);
            case "RESERVED" -> new ParseResult.Valid<>(RESERVED);
            case "IN_USE" -> new ParseResult.Valid<>(IN_USE);
            case "LOW_BATTERY" -> new ParseResult.Valid<>(LOW_BATTERY);
            case "WITHDRAWN" -> new ParseResult.Valid<>(WITHDRAWN);
            case "CHARGING" -> new ParseResult.Valid<>(CHARGING);
            case "REPAIRING" -> new ParseResult.Valid<>(REPAIRING);
            case "READY_FOR_SERVICE" -> new ParseResult.Valid<>(READY_FOR_SERVICE);
            case "RETIRED" -> new ParseResult.Valid<>(RETIRED);
            default -> new ParseResult.Invalid<>("must be a valid vehicle state");
        };
    }
}
