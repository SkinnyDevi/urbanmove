package com.urbanmove.analytics.architecture.model.common;

import com.urbanmove.analytics.architecture.model.ParseResult;

/** Referencia sellada a zona (Null Object para eventos o agregados sin zona única). */
public sealed interface ZoneRef permits ZoneId, ZoneRef.None {

    ZoneRef NONE = None.INSTANCE;

    boolean isPresent();

    /** Solo para serialización en límites HTTP/JSON; nunca usar dentro de la lógica de dominio. */
    String asNullableValue();

    static ParseResult<ZoneRef> parseNullable(String raw) {
        if (raw == null) {
            return new ParseResult.Valid<>(NONE);
        }
        return switch (ZoneId.parse(raw)) {
            case ParseResult.Valid<ZoneId> valid -> new ParseResult.Valid<>(valid.value());
            case ParseResult.Invalid<ZoneId> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    /** Representación explícita de ausencia de zona. */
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
