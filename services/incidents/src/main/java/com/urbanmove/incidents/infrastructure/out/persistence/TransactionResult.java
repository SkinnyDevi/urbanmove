package com.urbanmove.incidents.infrastructure.out.persistence;

import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Resultado sellado de una transacción. */
sealed interface TransactionResult {

    /** Todo guardado. */
    record Committed() implements TransactionResult {
    }

    /** No se cumplió una condición y no se ha guardado nada. */
    record GuardFailed(GuardedWrite.Guard guard, TransactionCanceledException cause) implements TransactionResult {
    }

    /** Otras transacciones simultáneas la impidieron en todos los intentos. */
    record Contended() implements TransactionResult {
    }
}
