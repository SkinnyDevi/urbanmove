package com.urbanmove.identity.unit;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.ports.out.security.TokenIssuer;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Dobles deterministas en memoria para seguridad, eventos y siembra en pruebas unitarias. */
final class IdentityTestFakes {

    private IdentityTestFakes() {
    }

    /** Implementación determinista de PasswordHasher que contabiliza verifyDummy. */
    static final class FakePasswordHasher implements PasswordHasher {

        private final AtomicInteger verifyCalls = new AtomicInteger();
        private final AtomicInteger verifyDummyCalls = new AtomicInteger();

        @Override
        public PasswordHash hash(NewPassword password) {
            return new PasswordHash("fake-hash:" + password.value());
        }

        @Override
        public boolean verify(RawPassword password, PasswordHash hash) {
            verifyCalls.incrementAndGet();
            return hash.value().equals("fake-hash:" + password.value());
        }

        @Override
        public void verifyDummy(RawPassword password) {
            verifyDummyCalls.incrementAndGet();
        }

        int verifyCalls() {
            return verifyCalls.get();
        }

        int verifyDummyCalls() {
            return verifyDummyCalls.get();
        }
    }

    /** Implementación determinista de TokenIssuer con validez estándar de 8 horas. */
    static final class FakeTokenIssuer implements TokenIssuer {

        @Override
        public AccessToken issue(ActiveAccount account, Instant issuedAt) {
            return new AccessToken(
                    "jwt:" + account.userId().value() + ":" + issuedAt.getEpochSecond(),
                    "Bearer",
                    28800L);
        }
    }

    /** Despachador de eventos seguro para hilos que registra todos los envíos. */
    static final class RecordingEventDispatcher implements EventDispatcher {

        private final List<OutgoingEvent> dispatched = new CopyOnWriteArrayList<>();

        @Override
        public void dispatch(List<OutgoingEvent> events) {
            dispatched.addAll(events);
        }

        List<OutgoingEvent> dispatched() {
            return List.copyOf(dispatched);
        }
    }

    /** Fuente fija de usuarios iniciales para pruebas de siembra. */
    static final class FixedUserSeedSource implements UserSeedSource {

        private final List<SeedUser> users;

        FixedUserSeedSource(List<SeedUser> users) {
            this.users = List.copyOf(users);
        }

        @Override
        public List<SeedUser> load() {
            return users;
        }
    }
}
