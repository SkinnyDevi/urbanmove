package com.urbanmove.datamartsbuilder.architecture.model.common;

/**
 * Patrón Null Object para referencias a zona operativa en el bloque C (docs/datamarts/README.md §3).
 */
public sealed interface ZoneRef permits ZoneId, ZoneRef.None {

    ZoneRef NONE = None.INSTANCE;

    boolean isPresent();

    /** Solo para serialización en límites HTTP/JSON/DynamoDB; nunca usar dentro de la lógica de dominio. */
    String asNullableValue();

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
