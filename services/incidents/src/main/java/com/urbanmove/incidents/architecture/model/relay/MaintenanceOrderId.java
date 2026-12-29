package com.urbanmove.incidents.architecture.model.relay;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador de una orden de `maintenance` (`mnt-...`). */
public record MaintenanceOrderId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^mnt-[a-z0-9-]+$");

    public MaintenanceOrderId {
        validate(value).orThrow("maintenanceOrderId");
    }

    public static ParseResult<MaintenanceOrderId> parse(String raw) {
        return validate(raw).map(MaintenanceOrderId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match " + PATTERN);
        }
        return new ParseResult.Valid<>(raw);
    }
}
