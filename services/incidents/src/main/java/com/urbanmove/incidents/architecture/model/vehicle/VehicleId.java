package com.urbanmove.incidents.architecture.model.vehicle;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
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
            return new Invalid<>("must match " + PATTERN);
        }
        return new Valid<>(raw);
    }
}
