package com.urbanmove.reservations.architecture.usecases;

import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;

/** Decide si una petición es nueva, una repetición o una clave reutilizada. */
public final class IdempotencyCheck {

    private final IdempotencyStore store;
    private final ReservationReader reader;
    private final Clock clock;

    public IdempotencyCheck(IdempotencyStore store, ReservationReader reader, Clock clock) {
        this.store = store;
        this.reader = reader;
        this.clock = clock;
    }

    public Verdict verdictOn(IdempotentRequest request) {
        return switch (store.find(request.key())) {
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> _ -> new Verdict.New();
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(var stored) -> matches(stored, request)
                    ? new Verdict.Repeated(currentStateOf(stored.resourceId()))
                    : new Verdict.KeyReused();
        };
    }

    private static boolean matches(IdempotencyStore.IdempotencyRecord stored, IdempotentRequest request) {
        return request.operation().equals(stored.operation()) && request.fingerprint().equals(stored.fingerprint());
    }

    /** La clave y su reserva se guardan en la misma transacción: que falte la reserva es una corrupción. */
    private Reservation currentStateOf(ReservationId reservationId) {
        return switch (reader.findById(reservationId)) {
            case Lookup.Found<Reservation>(var reservation) -> reservation.projectIfExpired(clock.instant());
            case Lookup.NotFound<Reservation> _ -> throw new IllegalStateException(
                    "Idempotency record references missing reservation: " + reservationId.value());
        };
    }

    /** Veredicto sobre la petición. */
    public sealed interface Verdict {

        /** Clave sin usar. */
        record New() implements Verdict {}

        /** Misma petición, ya aplicada sobre esta reserva. */
        record Repeated(Reservation reservation) implements Verdict {}

        /** La clave pertenece a otra petición. */
        record KeyReused() implements Verdict {}
    }
}
