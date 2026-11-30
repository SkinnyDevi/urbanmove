package com.urbanmove.analyticsingestion.domain;

import java.util.regex.Pattern;

/** Identificador de zona validado frente al contrato common.schema.json (^[a-z0-9-]+$). */
public record ZoneId(String value) implements ZoneRef {
    private static final Pattern PATTERN = Pattern.compile("^[a-z0-9-]+$");

    public ZoneId {
        if (value == null || !PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid zoneId: " + value);
        }
    }

    @Override
    public boolean isPresent() {
        return true;
    }

    @Override
    public String asNullableValue() {
        return value;
    }
}
