package com.urbanmove.incidents.infrastructure.out.persistence;

import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

/** Escritura dentro de una transacción y la condición que la protege. */
record GuardedWrite(Guard guard, TransactWriteItem request) {

    /** Condición de una escritura; si fallan varias, cuenta la que se declara antes. */
    enum Guard {
        UNUSED_KEY,
        NEW_INCIDENT,
        EXPECTED_VERSION,
        UNCONDITIONAL
    }
}
