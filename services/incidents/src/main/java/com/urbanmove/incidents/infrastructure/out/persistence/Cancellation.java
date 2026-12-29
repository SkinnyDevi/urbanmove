package com.urbanmove.incidents.infrastructure.out.persistence;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.IntStream;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

/** Cancelación de una transacción, con el motivo de cada escritura en el mismo orden. */
record Cancellation(List<GuardedWrite> writes, TransactionCanceledException cause) {

    private static final String NO_REASON = "None";
    private static final String CONDITION_FAILED = "ConditionalCheckFailed";
    private static final String CONFLICT = "TransactionConflict";

    Optional<GuardedWrite.Guard> failedGuard() {
        List<String> codes = codes();
        return IntStream.range(0, Math.min(writes.size(), codes.size()))
                .filter(position -> codes.get(position).equals(CONDITION_FAILED))
                .mapToObj(position -> writes.get(position).guard())
                .min(GuardedWrite.Guard::compareTo);
    }

    /** Ningún otro motivo la impidió, así que se puede repetir. */
    boolean isPureConflict() {
        List<String> codes = codes();
        return codes.contains(CONFLICT)
                && codes.stream().allMatch(code -> code.equals(CONFLICT) || code.equals(NO_REASON));
    }

    private List<String> codes() {
        return cause.cancellationReasons().stream()
                .map(reason -> Objects.requireNonNullElse(reason.code(), NO_REASON))
                .toList();
    }
}
