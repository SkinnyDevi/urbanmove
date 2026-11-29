package com.urbanmove.analyticsingestion.domain;

/** Null Object para referencias de zona en eventos sin zona única (docs/datamarts/README.md 3). */
public sealed interface ZoneRef permits ZoneId, ZoneRef.None {
    ZoneRef NONE = None.INSTANCE;

    boolean isPresent();

    /** Solo para serialización en límites JSON; nunca usar en lógica de dominio. */
    String asNullableValue();

    static ZoneRef ofNullable(String value) {
        if (value == null || value.isBlank()) {
            return NONE;
        }
        return new ZoneId(value);
    }

    enum None implements ZoneRef {
        INSTANCE;

        @Override
        public boolean isPresent() {
            return false;
        }

        @Override
        public String asNullableValue() {
            return null;
        }
    }
}
