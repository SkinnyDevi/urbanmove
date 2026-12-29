package com.urbanmove.incidents.infrastructure.out.persistence;

import java.util.stream.Stream;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactionInProgressException;

/** Rechazos de DynamoDB a una transacción. */
interface Cancellations {

    String NONE = "None";
    String CONDITION = "ConditionalCheckFailed";
    String CONFLICT = "TransactionConflict";

    /** Cancelación con el motivo de cada escritura, en su orden. */
    static TransactionCanceledException canceled(String... codes) {
        return TransactionCanceledException.builder()
                .message("Transaction cancelled")
                .cancellationReasons(Stream.of(codes)
                        .map(code -> CancellationReason.builder().code(code).build())
                        .toList())
                .build();
    }

    static TransactionInProgressException inProgress() {
        return TransactionInProgressException.builder().message("In progress").build();
    }
}
