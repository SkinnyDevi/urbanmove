package com.urbanmove.incidents.architecture.model.access;

import com.urbanmove.incidents.architecture.model.ParseResult;
import java.util.regex.Pattern;

/** Identificador de un servicio técnico (`svc-...`). */
public record ServiceId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^svc-[a-z0-9-]+$");

    public ServiceId {
        validate(value).orThrow("serviceId");
    }

    public static ParseResult<ServiceId> parse(String raw) {
        return validate(raw).map(ServiceId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match " + PATTERN);
        }
        return new ParseResult.Valid<>(raw);
    }
}
