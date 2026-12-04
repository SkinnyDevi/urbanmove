package com.urbanmove.history.domain;

/** Null Object para referencias de zona en eventos sin zona única (docs/datamarts/README.md 3). */
public sealed interface ZoneRef permits ZoneId, ZoneRef.None {
    ZoneRef NONE = None.INSTANCE;

    boolean isPresent();

    /** Solo para serialización en límites JSON; nunca usar dentro de la lógica de dominio. */
    String asNullableValue();

    static ZoneRef ofNullable(String value) {
        throw new UnsupportedOperationException("Not implemented yet");
    }

    enum None implements ZoneRef {
        INSTANCE;

        @Override
        public boolean isPresent() {
            throw new UnsupportedOperationException("Not implemented yet");
        }

        @Override
        public String asNullableValue() {
            throw new UnsupportedOperationException("Not implemented yet");
        }
    }
}
