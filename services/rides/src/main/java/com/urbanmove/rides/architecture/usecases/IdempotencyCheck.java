package com.urbanmove.rides.architecture.usecases;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;

/** Decide si una petición es nueva, una repetición o una clave reutilizada. */
public final class IdempotencyCheck {

    private final IdempotencyStore store;
    private final RideReader reader;

    public IdempotencyCheck(IdempotencyStore store, RideReader reader) {
        this.store = store;
        this.reader = reader;
    }

    public Verdict verdictOn(IdempotentRequest request) {
        return switch (store.find(request.key())) {
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> ignored -> new Verdict.New();
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(var stored) -> matches(stored, request)
                    ? appliedTo(stored.resourceId())
                    : new Verdict.KeyReused();
        };
    }

    private static boolean matches(IdempotencyStore.IdempotencyRecord stored, IdempotentRequest request) {
        return request.operation().equals(stored.operation()) && request.fingerprint().equals(stored.fingerprint());
    }

    private Verdict appliedTo(RideId rideId) {
        return switch (reader.findById(rideId)) {
            case Lookup.Found<Ride>(var ride) -> new Verdict.Repeated(ride);
            case Lookup.NotFound<Ride> ignored -> new Verdict.Unresolved();
        };
    }

    /** Veredicto sobre la petición. */
    public sealed interface Verdict {

        /** Primera vez que se usa la clave. */
        record New() implements Verdict {}

        /** Misma petición ya aplicada, con el viaje en su estado actual. */
        record Repeated(Ride ride) implements Verdict {}

        /** Misma petición, pero su viaje todavía no se puede leer. */
        record Unresolved() implements Verdict {}

        /** La clave pertenece a otra petición. */
        record KeyReused() implements Verdict {}
    }
}
