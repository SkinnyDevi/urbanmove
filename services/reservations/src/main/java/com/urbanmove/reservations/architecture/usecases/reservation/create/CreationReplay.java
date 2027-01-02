package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.usecases.IdempotencyCheck;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import java.util.Optional;

/** Respuesta a una creación cuya `Idempotency-Key` ya se había usado. */
final class CreationReplay {

    private final IdempotencyCheck idempotency;

    CreationReplay(IdempotencyCheck idempotency) {
        this.idempotency = idempotency;
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    Optional<CreateReservation.Result> of(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New _ -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(var reservation) ->
                    Optional.of(new CreateReservation.Result.Replayed(reservation));
            case IdempotencyCheck.Verdict.KeyReused _ ->
                    Optional.of(new CreateReservation.Result.IdempotencyKeyReused());
        };
    }
}
