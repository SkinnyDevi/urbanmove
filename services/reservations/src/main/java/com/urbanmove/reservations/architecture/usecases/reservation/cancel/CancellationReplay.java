package com.urbanmove.reservations.architecture.usecases.reservation.cancel;

import com.urbanmove.reservations.architecture.ports.in.reservation.CancelReservation;
import com.urbanmove.reservations.architecture.usecases.IdempotencyCheck;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import java.util.Optional;

/** Respuesta a una cancelación cuya `Idempotency-Key` ya se había usado. */
final class CancellationReplay {

    private final IdempotencyCheck idempotency;

    CancellationReplay(IdempotencyCheck idempotency) {
        this.idempotency = idempotency;
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    Optional<CancelReservation.Result> of(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New _ -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(var reservation) ->
                    Optional.of(new CancelReservation.Result.Replayed(reservation));
            case IdempotencyCheck.Verdict.KeyReused _ ->
                    Optional.of(new CancelReservation.Result.IdempotencyKeyReused());
        };
    }
}
