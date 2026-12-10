package com.urbanmove.reservations.architecture.model.vehicle;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador único de un vehículo de la flota (`veh-...`). */
public record VehicleId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^veh-[a-z0-9-]+$");

    public VehicleId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid vehicleId: " + invalid.reason());
        }
    }

    public static ParseResult<VehicleId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new VehicleId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^veh-[a-z0-9-]+$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
