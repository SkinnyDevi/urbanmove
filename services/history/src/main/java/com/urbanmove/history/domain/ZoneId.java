package com.urbanmove.history.domain;

/** Identificador de zona (slug) con el formato de los contratos (common.schema.json: ^[a-z0-9-]+$). */
public record ZoneId(String value) implements ZoneRef {
    @Override
    public boolean isPresent() {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    @Override
    public String asNullableValue() {
        throw new UnsupportedOperationException("Not implemented yet");
    }
}
