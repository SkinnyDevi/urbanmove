package com.urbanmove.identity.architecture.usecases;

import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import java.util.Objects;

/** Decide si una petición es nueva, una repetición o una clave reutilizada. */
public final class IdempotencyCheck {

    private final IdempotencyStore store;
    private final UserReader reader;

    public IdempotencyCheck(IdempotencyStore store, UserReader reader) {
        this.store = Objects.requireNonNull(store, "store");
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    public Verdict verdictOn(IdempotentRequest request) {
        return switch (store.find(request.key())) {
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> _ -> new Verdict.New();
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(var stored) -> matches(stored, request)
                    ? new Verdict.Repeated(accountOf(stored.resourceId()))
                    : new Verdict.KeyReused();
        };
    }

    private static boolean matches(IdempotencyStore.IdempotencyRecord stored, IdempotentRequest request) {
        return request.operation().equals(stored.operation()) && request.fingerprint().equals(stored.fingerprint());
    }

    /** La clave y su cuenta se guardan en la misma transacción: que falte la cuenta es una corrupción. */
    private UserAccount accountOf(UserId userId) {
        return switch (reader.findById(userId)) {
            case Lookup.Found<UserAccount>(var account) -> account;
            case Lookup.NotFound<UserAccount> _ -> throw new IllegalStateException(
                    "Idempotency record references missing user: " + userId.value());
        };
    }

    /** Veredicto sobre la petición. */
    public sealed interface Verdict {

        /** Clave sin usar. */
        record New() implements Verdict {}

        /** Misma petición, ya aplicada sobre esta cuenta. */
        record Repeated(UserAccount account) implements Verdict {}

        /** La clave pertenece a otra petición. */
        record KeyReused() implements Verdict {}
    }
}
