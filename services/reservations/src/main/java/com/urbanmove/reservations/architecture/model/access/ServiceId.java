package com.urbanmove.reservations.architecture.model.access;

import com.urbanmove.reservations.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador de servicio para tokens técnicos (`svc-...`). */
public record ServiceId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^svc-[a-z0-9-]+$");

    public ServiceId {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid serviceId: " + invalid.reason());
        }
    }

    public static ParseResult<ServiceId> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new ServiceId(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^svc-[a-z0-9-]+$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
