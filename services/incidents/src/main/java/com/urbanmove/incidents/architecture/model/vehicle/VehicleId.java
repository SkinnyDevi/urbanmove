package com.urbanmove.incidents.architecture.model.vehicle;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador de un vehículo de la flota (`veh-...`). */
public record VehicleId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^veh-[a-z0-9-]+$");

    public VehicleId {
        validate(value).orThrow("vehicleId");
    }

    public static ParseResult<VehicleId> parse(String raw) {
        return validate(raw).map(VehicleId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match " + PATTERN);
        }
        return new ParseResult.Valid<>(raw);
    }
}
