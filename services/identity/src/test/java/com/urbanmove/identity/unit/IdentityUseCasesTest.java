package com.urbanmove.identity.unit;

import com.urbanmove.identity.architecture.model.access.Caller;
import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.access.ServiceId;
import com.urbanmove.identity.architecture.model.account.DomainEvent;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.in.account.DeleteCurrentUser;
import com.urbanmove.identity.architecture.ports.in.account.GetCurrentUser;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.in.administration.GetUser;
import com.urbanmove.identity.architecture.ports.in.administration.ListUsers;
import com.urbanmove.identity.architecture.ports.in.administration.UpdateUserRoles;
import com.urbanmove.identity.architecture.ports.in.authentication.AuthenticateUser;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import com.urbanmove.identity.architecture.usecases.account.DeleteCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.GetCurrentUserUseCase;
import com.urbanmove.identity.architecture.usecases.account.RegisterUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.GetUserUseCase;
import com.urbanmove.identity.architecture.usecases.administration.ListUsersUseCase;
import com.urbanmove.identity.architecture.usecases.administration.UpdateUserRolesUseCase;
import com.urbanmove.identity.architecture.usecases.authentication.AuthenticateUserUseCase;
import com.urbanmove.identity.architecture.usecases.seeding.SeedUsersUseCase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pruebas unitarias exhaustivas de los 8 casos de uso de identity. */
@DisplayName("Casos de uso de identity")
final class IdentityUseCasesTest {

    private static final Instant T0 = Instant.parse("2026-11-15T08:55:00Z");
    private static final Instant T1 = Instant.parse("2026-11-15T10:15:00Z");
    private static final Instant T2 = Instant.parse("2026-11-15T12:00:00Z");
    private static final NewPassword VALID_PASSWORD = new NewPassword("StrongPassword2026!");
    private static final UUID CORRELATION_ID = UUID.fromString("7f3c2a10-4b5e-4c8d-9a1f-2e6b7c8d9e01");

    private InMemoryIdentityStore store;
    private IdentityTestFakes.FakePasswordHasher passwordHasher;
    private IdentityTestFakes.FakeTokenIssuer tokenIssuer;
    private IdentityTestFakes.RecordingEventDispatcher eventDispatcher;
    private AtomicReference<Instant> currentInstant;
    private Clock clock;
    private AtomicInteger userSequence;

    private RegisterUserUseCase registerUser;
    private AuthenticateUserUseCase authenticateUser;
    private GetCurrentUserUseCase getCurrentUser;
    private DeleteCurrentUserUseCase deleteCurrentUser;
    private ListUsersUseCase listUsers;
    private GetUserUseCase getUser;
    private UpdateUserRolesUseCase updateUserRoles;

    @BeforeEach
    void setUp() {
        store = new InMemoryIdentityStore();
        passwordHasher = new IdentityTestFakes.FakePasswordHasher();
        tokenIssuer = new IdentityTestFakes.FakeTokenIssuer();
        eventDispatcher = new IdentityTestFakes.RecordingEventDispatcher();
        currentInstant = new AtomicReference<>(T0);
        clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return currentInstant.get();
            }
        };
        userSequence = new AtomicInteger(0);

        registerUser = new RegisterUserUseCase(
                store,
                store,
                store,
                passwordHasher,
                eventDispatcher,
                () -> new UserId("usr-" + String.format("%04d", userSequence.incrementAndGet())),
                UUID::randomUUID,
                clock);
        authenticateUser = new AuthenticateUserUseCase(store, passwordHasher, tokenIssuer, clock);
        getCurrentUser = new GetCurrentUserUseCase(store);
        deleteCurrentUser = new DeleteCurrentUserUseCase(store, store, clock);
        listUsers = new ListUsersUseCase(store);
        getUser = new GetUserUseCase(store);
        updateUserRoles = new UpdateUserRolesUseCase(store, store, clock);
    }

    private UserAccount.Active registerActiveUser(String email, String fullName, UUID idempotencyKey) {
        RegisterUser.Result result = registerUser.execute(new RegisterUser.Command(
                new EmailAddress(email),
                VALID_PASSWORD,
                new FullName(fullName),
                idempotencyKey,
                CORRELATION_ID));
        return assertInstanceOf(RegisterUser.Result.Created.class, result).account();
    }

    @Nested
    @DisplayName("Registro e idempotencia (RegisterUser)")
    final class Registration {

        @Test
        @DisplayName("Registra cuenta activa con rol user y despacha UserRegistered")
        void registersActiveUserAndDispatchesUserRegistered() {
            RegisterUser.Result result = registerUser.execute(new RegisterUser.Command(
                    new EmailAddress("  Laura@Example.COM "),
                    VALID_PASSWORD,
                    new FullName("  Laura Santana  "),
                    UUID.randomUUID(),
                    CORRELATION_ID));

            var created = assertInstanceOf(RegisterUser.Result.Created.class, result);
            assertEquals(new UserId("usr-0001"), created.account().userId());
            assertEquals(new EmailAddress("laura@example.com"), created.account().email());
            assertEquals(RoleSet.of(Role.USER), created.account().roles());
            assertEquals(1L, created.account().version());
            assertEquals(T0, created.account().createdAt());

            assertEquals(1, eventDispatcher.dispatched().size());
            EventDispatcher.OutgoingEvent outgoing = eventDispatcher.dispatched().getFirst();
            assertEquals(CORRELATION_ID, outgoing.correlationId());
            DomainEvent.UserRegistered payload = assertInstanceOf(
                    DomainEvent.UserRegistered.class, outgoing.event());
            assertEquals(new UserId("usr-0001"), payload.userId());
            assertEquals(new EmailAddress("laura@example.com"), payload.email());
            assertEquals(new FullName("Laura Santana"), payload.fullName());
            assertEquals(Role.USER, payload.role());
        }

        @Test
        @DisplayName("Reproduce la misma cuenta ante repetición idempotente sin publicar otro evento ni incluir contraseña en la huella")
        void replaysSameAccountOnRepeatedIdempotencyKeyWithoutPasswordInFingerprint() {
            UUID key = UUID.randomUUID();
            UserAccount.Active first = registerActiveUser("laura@example.com", "Laura Santana", key);

            RegisterUser.Result replay = registerUser.execute(new RegisterUser.Command(
                    new EmailAddress("LAURA@example.com"),
                    new NewPassword("AnotherValidPassword2026!"),
                    new FullName("  Laura Santana "),
                    key,
                    UUID.randomUUID()));

            var replayed = assertInstanceOf(RegisterUser.Result.Replayed.class, replay);
            assertEquals(first, replayed.account());
            assertEquals(1, eventDispatcher.dispatched().size());
        }

        @Test
        @DisplayName("Rechaza la reutilización de Idempotency-Key con otro correo o nombre")
        void rejectsReusedIdempotencyKeyWithDifferentPayload() {
            UUID key = UUID.randomUUID();
            registerActiveUser("laura@example.com", "Laura Santana", key);

            RegisterUser.Result differentEmail = registerUser.execute(new RegisterUser.Command(
                    new EmailAddress("other@example.com"),
                    VALID_PASSWORD,
                    new FullName("Laura Santana"),
                    key,
                    CORRELATION_ID));
            assertInstanceOf(RegisterUser.Result.IdempotencyKeyReused.class, differentEmail);

            RegisterUser.Result differentName = registerUser.execute(new RegisterUser.Command(
                    new EmailAddress("laura@example.com"),
                    VALID_PASSWORD,
                    new FullName("Laura Different"),
                    key,
                    CORRELATION_ID));
            assertInstanceOf(RegisterUser.Result.IdempotencyKeyReused.class, differentName);
        }

        @Test
        @DisplayName("Devuelve EmailAlreadyRegistered si el correo ya tiene cuenta activa")
        void rejectsDuplicateEmail() {
            registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());

            RegisterUser.Result duplicate = registerUser.execute(new RegisterUser.Command(
                    new EmailAddress("LAURA@EXAMPLE.COM"),
                    VALID_PASSWORD,
                    new FullName("Laura Santana"),
                    UUID.randomUUID(),
                    CORRELATION_ID));

            assertInstanceOf(RegisterUser.Result.EmailAlreadyRegistered.class, duplicate);
            assertEquals(1, eventDispatcher.dispatched().size());
        }

        @Test
        @DisplayName("Dos altas simultáneas con el mismo correo solo crean exactamente una cuenta")
        void concurrentRegistrationsWithSameEmailCreateExactlyOneAccount() throws Exception {
            int threads = 8;
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<RegisterUser.Result>> futures = new ArrayList<>();

            try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
                for (int i = 0; i < threads; i++) {
                    UUID key = UUID.randomUUID();
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        return registerUser.execute(new RegisterUser.Command(
                                new EmailAddress("race@example.com"),
                                VALID_PASSWORD,
                                new FullName("Race User"),
                                key,
                                CORRELATION_ID));
                    }));
                }
                ready.await();
                start.countDown();

                int createdCount = 0;
                int conflictCount = 0;
                for (Future<RegisterUser.Result> future : futures) {
                    RegisterUser.Result result = future.get();
                    if (result instanceof RegisterUser.Result.Created) {
                        createdCount++;
                    } else if (result instanceof RegisterUser.Result.EmailAlreadyRegistered) {
                        conflictCount++;
                    }
                }
                assertEquals(1, createdCount);
                assertEquals(threads - 1, conflictCount);
                assertEquals(1, eventDispatcher.dispatched().size());
            }
        }

        @Test
        @DisplayName("Carrera de escritura con la misma Idempotency-Key resuelve como Replayed o IdempotencyKeyReused")
        void resolvesIdempotencyConflictReturnedByWriter() {
            UUID key = UUID.randomUUID();
            UserAccount.Active existing = registerActiveUser("laura@example.com", "Laura Santana", key);

            IdempotencyStore racingStore = new IdempotencyStore() {
                private final AtomicInteger calls = new AtomicInteger(0);

                @Override
                public Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
                    if (calls.getAndIncrement() == 0) {
                        return new Lookup.NotFound<>();
                    }
                    return store.find(idempotencyKey);
                }
            };
            RegisterUserUseCase racingUseCase = new RegisterUserUseCase(
                    store,
                    store,
                    racingStore,
                    passwordHasher,
                    eventDispatcher,
                    () -> new UserId("usr-9999"),
                    UUID::randomUUID,
                    clock);

            RegisterUser.Result samePayload = racingUseCase.execute(new RegisterUser.Command(
                    new EmailAddress("laura@example.com"),
                    VALID_PASSWORD,
                    new FullName("Laura Santana"),
                    key,
                    CORRELATION_ID));
            var replayed = assertInstanceOf(RegisterUser.Result.Replayed.class, samePayload);
            assertEquals(existing, replayed.account());
            assertEquals(1, eventDispatcher.dispatched().size());

            IdempotencyStore racingMismatchStore = new IdempotencyStore() {
                private final AtomicInteger calls = new AtomicInteger(0);

                @Override
                public Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
                    if (calls.getAndIncrement() == 0) {
                        return new Lookup.NotFound<>();
                    }
                    return store.find(idempotencyKey);
                }
            };
            RegisterUserUseCase racingMismatchUseCase = new RegisterUserUseCase(
                    store,
                    store,
                    racingMismatchStore,
                    passwordHasher,
                    eventDispatcher,
                    () -> new UserId("usr-9998"),
                    UUID::randomUUID,
                    clock);

            RegisterUser.Result differentPayload = racingMismatchUseCase.execute(new RegisterUser.Command(
                    new EmailAddress("other@example.com"),
                    VALID_PASSWORD,
                    new FullName("Other User"),
                    key,
                    CORRELATION_ID));
            assertInstanceOf(RegisterUser.Result.IdempotencyKeyReused.class, differentPayload);
        }
    }

    @Nested
    @DisplayName("Autenticación y anti-enumeración (AuthenticateUser)")
    final class AuthenticationAndAntiEnumeration {

        @Test
        @DisplayName("Autentica una cuenta activa y emite AccessToken sin llamar a verifyDummy")
        void authenticatesActiveAccount() {
            UserAccount.Active account = registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());
            currentInstant.set(T1);

            AuthenticateUser.Result result = authenticateUser.execute(new AuthenticateUser.Command(
                    new EmailAddress("LAURA@example.com"),
                    new RawPassword(VALID_PASSWORD.value())));

            var authenticated = assertInstanceOf(AuthenticateUser.Result.Authenticated.class, result);
            assertEquals(account, authenticated.account());
            AuthenticateUser.AccessToken token = authenticated.token();
            assertEquals("Bearer", token.tokenType());
            assertEquals(28800L, token.expiresInSeconds());
            assertTrue(token.accessToken().contains(account.userId().value()));
            assertFalse(token.toString().contains(token.accessToken()));
            assertEquals(1, passwordHasher.verifyCalls());
            assertEquals(0, passwordHasher.verifyDummyCalls());
        }

        @Test
        @DisplayName("Contraseña incorrecta devuelve InvalidCredentials")
        void rejectsWrongPassword() {
            registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());

            AuthenticateUser.Result result = authenticateUser.execute(new AuthenticateUser.Command(
                    new EmailAddress("laura@example.com"),
                    new RawPassword("WrongPassword!")));

            assertInstanceOf(AuthenticateUser.Result.InvalidCredentials.class, result);
            assertEquals(1, passwordHasher.verifyCalls());
            assertEquals(0, passwordHasher.verifyDummyCalls());
        }

        @Test
        @DisplayName("Correo desconocido ejecuta verifyDummy y devuelve InvalidCredentials")
        void runsDummyVerificationForUnknownEmail() {
            AuthenticateUser.Result result = authenticateUser.execute(new AuthenticateUser.Command(
                    new EmailAddress("unknown@example.com"),
                    new RawPassword("AnyPassword")));

            assertInstanceOf(AuthenticateUser.Result.InvalidCredentials.class, result);
            assertEquals(0, passwordHasher.verifyCalls());
            assertEquals(1, passwordHasher.verifyDummyCalls());
        }

        @Test
        @DisplayName("Cuenta dada de baja ejecuta verifyDummy y devuelve InvalidCredentials")
        void runsDummyVerificationForDeletedAccount() {
            UserAccount.Active active = registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());
            currentInstant.set(T1);
            deleteCurrentUser.execute(new DeleteCurrentUser.Command(
                    new Caller.Human(active.userId(), active.roles())));

            AuthenticateUser.Result afterNormalDelete = authenticateUser.execute(new AuthenticateUser.Command(
                    new EmailAddress("laura@example.com"),
                    new RawPassword(VALID_PASSWORD.value())));
            assertInstanceOf(AuthenticateUser.Result.InvalidCredentials.class, afterNormalDelete);
            assertEquals(1, passwordHasher.verifyDummyCalls());

            UserAccount.Deleted staleDeleted = new UserAccount.Deleted(
                    new UserId("usr-stale"), RoleSet.of(Role.USER), 2L, T0, T1, T1);
            store.putStaleEmailMapping(new EmailAddress("stale@example.com"), staleDeleted);

            AuthenticateUser.Result foundDeleted = authenticateUser.execute(new AuthenticateUser.Command(
                    new EmailAddress("stale@example.com"),
                    new RawPassword(VALID_PASSWORD.value())));
            assertInstanceOf(AuthenticateUser.Result.InvalidCredentials.class, foundDeleted);
            assertEquals(2, passwordHasher.verifyDummyCalls());
        }
    }

    @Nested
    @DisplayName("Cuenta propia y baja lógica (GetCurrentUser y DeleteCurrentUser)")
    final class CurrentUserAndSoftDelete {

        @Test
        @DisplayName("GetCurrentUser distingue cuenta activa, dada de baja, inexistente y token de servicio")
        void getCurrentUserHandlesAllOutcomes() {
            UserAccount.Active active = registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());
            Caller human = new Caller.Human(active.userId(), active.roles());
            Caller service = new Caller.Service(new ServiceId("svc-incidents"), RoleSet.of(Role.ADMIN));

            var found = assertInstanceOf(
                    GetCurrentUser.Result.Found.class,
                    getCurrentUser.execute(new GetCurrentUser.Query(human)));
            assertEquals(active, found.account());

            assertInstanceOf(
                    GetCurrentUser.Result.NotAUserAccount.class,
                    getCurrentUser.execute(new GetCurrentUser.Query(service)));

            assertInstanceOf(
                    GetCurrentUser.Result.NotFound.class,
                    getCurrentUser.execute(new GetCurrentUser.Query(
                            new Caller.Human(new UserId("usr-missing"), RoleSet.of(Role.USER)))));

            currentInstant.set(T1);
            deleteCurrentUser.execute(new DeleteCurrentUser.Command(human));
            assertInstanceOf(
                    GetCurrentUser.Result.AccountDeleted.class,
                    getCurrentUser.execute(new GetCurrentUser.Query(human)));
        }

        @Test
        @DisplayName("DeleteCurrentUser es idempotente, libera el candado de correo y permite re-registro con nuevo userId")
        void softDeleteIsIdempotentAndReleasesEmailForFutureRegistration() {
            UserAccount.Active first = registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());
            Caller human = new Caller.Human(first.userId(), first.roles());

            currentInstant.set(T1);
            assertInstanceOf(
                    DeleteCurrentUser.Result.Deleted.class,
                    deleteCurrentUser.execute(new DeleteCurrentUser.Command(human)));
            assertFalse(store.hasEmailLock(new EmailAddress("laura@example.com")));

            currentInstant.set(T2);
            assertInstanceOf(
                    DeleteCurrentUser.Result.AlreadyDeleted.class,
                    deleteCurrentUser.execute(new DeleteCurrentUser.Command(human)));

            var foundStored = assertInstanceOf(Lookup.Found.class, store.findById(first.userId()));
            UserAccount.Deleted deleted = assertInstanceOf(UserAccount.Deleted.class, foundStored.value());
            assertEquals(T1, deleted.deletedAt());
            assertEquals(2L, deleted.version());

            UserAccount.Active reregistered = registerActiveUser(
                    "laura@example.com", "Laura Santana", UUID.randomUUID());
            assertNotEquals(first.userId(), reregistered.userId());
            assertEquals(new EmailAddress("laura@example.com"), reregistered.email());
            assertEquals(1L, reregistered.version());
        }

        @Test
        @DisplayName("DeleteCurrentUser exige invocador humano con rol user y devuelve NotFound si no existe")
        void deleteCurrentUserChecksAuthorizationAndMissingAccount() {
            Caller service = new Caller.Service(new ServiceId("svc-bot"), RoleSet.of(Role.USER));
            Caller adminOnly = new Caller.Human(new UserId("usr-admin"), RoleSet.of(Role.ADMIN));
            Caller missingUser = new Caller.Human(new UserId("usr-missing"), RoleSet.of(Role.USER));

            assertInstanceOf(
                    DeleteCurrentUser.Result.Forbidden.class,
                    deleteCurrentUser.execute(new DeleteCurrentUser.Command(service)));
            assertInstanceOf(
                    DeleteCurrentUser.Result.Forbidden.class,
                    deleteCurrentUser.execute(new DeleteCurrentUser.Command(adminOnly)));
            assertInstanceOf(
                    DeleteCurrentUser.Result.NotFound.class,
                    deleteCurrentUser.execute(new DeleteCurrentUser.Command(missingUser)));
        }

        @Test
        @DisplayName("DeleteCurrentUser reintenta ante conflicto optimista y lanza IllegalStateException tras 5 intentos")
        void deleteCurrentUserRetriesOptimisticConflictAndThrowsAfterFiveAttempts() {
            UserAccount.Active active = registerActiveUser("laura@example.com", "Laura Santana", UUID.randomUUID());
            Caller human = new Caller.Human(active.userId(), active.roles());
            AtomicInteger attempts = new AtomicInteger(0);

            UserWriter failOnceWriter = new UserWriter() {
                @Override
                public CreateRegistrationOutcome createWithRegistration(
                        UserAccount.Active account,
                        UUID idempotencyKey,
                        IdempotencyStore.IdempotencyRecord idempotencyRecord,
                        List<EventDispatcher.OutgoingEvent> events) {
                    return store.createWithRegistration(account, idempotencyKey, idempotencyRecord, events);
                }

                @Override
                public CreateSeededOutcome createSeeded(
                        UserAccount.Active account, List<EventDispatcher.OutgoingEvent> events) {
                    return store.createSeeded(account, events);
                }

                @Override
                public UpdateRolesOutcome updateRoles(
                        UserAccount.Active updatedAccount, RoleSet previousRoles, long expectedVersion) {
                    return store.updateRoles(updatedAccount, previousRoles, expectedVersion);
                }

                @Override
                public DeleteAccountOutcome deleteAccount(
                        UserAccount.Deleted deletedAccount, EmailAddress releasedEmail, long expectedVersion) {
                    if (attempts.getAndIncrement() == 0) {
                        return new DeleteAccountOutcome.ConcurrentUpdate();
                    }
                    return store.deleteAccount(deletedAccount, releasedEmail, expectedVersion);
                }
            };

            DeleteCurrentUserUseCase retryingDelete = new DeleteCurrentUserUseCase(store, failOnceWriter, clock);
            assertInstanceOf(
                    DeleteCurrentUser.Result.Deleted.class,
                    retryingDelete.execute(new DeleteCurrentUser.Command(human)));
            assertEquals(2, attempts.get());

            UserAccount.Active second = registerActiveUser("second@example.com", "Second User", UUID.randomUUID());
            AtomicInteger alwaysConflictAttempts = new AtomicInteger(0);
            UserWriter alwaysConflictWriter = new UserWriter() {
                @Override
                public CreateRegistrationOutcome createWithRegistration(
                        UserAccount.Active account,
                        UUID idempotencyKey,
                        IdempotencyStore.IdempotencyRecord idempotencyRecord,
                        List<EventDispatcher.OutgoingEvent> events) {
                    return store.createWithRegistration(account, idempotencyKey, idempotencyRecord, events);
                }

                @Override
                public CreateSeededOutcome createSeeded(
                        UserAccount.Active account, List<EventDispatcher.OutgoingEvent> events) {
                    return store.createSeeded(account, events);
                }

                @Override
                public UpdateRolesOutcome updateRoles(
                        UserAccount.Active updatedAccount, RoleSet previousRoles, long expectedVersion) {
                    return store.updateRoles(updatedAccount, previousRoles, expectedVersion);
                }

                @Override
                public DeleteAccountOutcome deleteAccount(
                        UserAccount.Deleted deletedAccount, EmailAddress releasedEmail, long expectedVersion) {
                    alwaysConflictAttempts.incrementAndGet();
                    return new DeleteAccountOutcome.ConcurrentUpdate();
                }
            };

            DeleteCurrentUserUseCase exhaustedDelete =
                    new DeleteCurrentUserUseCase(store, alwaysConflictWriter, clock);
            IllegalStateException thrown = assertThrows(
                    IllegalStateException.class,
                    () -> exhaustedDelete.execute(new DeleteCurrentUser.Command(
                            new Caller.Human(second.userId(), second.roles()))));
            assertEquals(5, alwaysConflictAttempts.get());
            assertTrue(thrown.getMessage().contains("5 concurrent update attempts"));
        }
    }

    @Nested
    @DisplayName("Administración de cuentas (ListUsers, GetUser y UpdateUserRoles)")
    final class Administration {

        private final Caller humanAdmin = new Caller.Human(new UserId("usr-admin"), RoleSet.of(Role.ADMIN));
        private final Caller serviceAdmin = new Caller.Service(
                new ServiceId("svc-reservation-expiration"), RoleSet.of(Role.ADMIN));
        private final Caller regularUser = new Caller.Human(new UserId("usr-user"), RoleSet.of(Role.USER));

        @Test
        @DisplayName("Rechaza tokens de servicio y usuarios sin rol admin en todas las rutas administrativas")
        void forbidsServiceTokensAndNonAdmins() {
            UserId target = new UserId("usr-0001");

            assertInstanceOf(ListUsers.Result.Forbidden.class,
                    listUsers.execute(new ListUsers.Query(
                            serviceAdmin, Optional.empty(), Optional.empty(), 50, Optional.empty())));
            assertInstanceOf(ListUsers.Result.Forbidden.class,
                    listUsers.execute(new ListUsers.Query(
                            regularUser, Optional.empty(), Optional.empty(), 50, Optional.empty())));

            assertInstanceOf(GetUser.Result.Forbidden.class,
                    getUser.execute(new GetUser.Query(serviceAdmin, target)));
            assertInstanceOf(GetUser.Result.Forbidden.class,
                    getUser.execute(new GetUser.Query(regularUser, target)));

            assertInstanceOf(UpdateUserRoles.Result.Forbidden.class,
                    updateUserRoles.execute(new UpdateUserRoles.Command(
                            serviceAdmin, target, RoleSet.of(Role.MAINTENANCE))));
            assertInstanceOf(UpdateUserRoles.Result.Forbidden.class,
                    updateUserRoles.execute(new UpdateUserRoles.Command(
                            regularUser, target, RoleSet.of(Role.MAINTENANCE))));
        }

        @Test
        @DisplayName("ListUsers filtra por rol y estado y pagina con cursor usando sus propios tipos")
        void listsUsersWithFiltersAndPagination() {
            UserAccount.Active u1 = registerActiveUser("u1@example.com", "User One", UUID.randomUUID());
            UserAccount.Active u2 = registerActiveUser("u2@example.com", "User Two", UUID.randomUUID());
            UserAccount.Active u3 = registerActiveUser("u3@example.com", "User Three", UUID.randomUUID());

            currentInstant.set(T1);
            updateUserRoles.execute(new UpdateUserRoles.Command(
                    humanAdmin, u2.userId(), RoleSet.of(Role.MAINTENANCE)));
            deleteCurrentUser.execute(new DeleteCurrentUser.Command(
                    new Caller.Human(u3.userId(), u3.roles())));

            var page1 = assertInstanceOf(ListUsers.Result.Listed.class, listUsers.execute(
                    new ListUsers.Query(humanAdmin, Optional.empty(), Optional.empty(), 2, Optional.empty())));
            assertEquals(2, page1.page().items().size());
            assertTrue(page1.page().nextCursor().isPresent());

            var page2 = assertInstanceOf(ListUsers.Result.Listed.class, listUsers.execute(
                    new ListUsers.Query(
                            humanAdmin, Optional.empty(), Optional.empty(), 2, page1.page().nextCursor())));
            assertEquals(1, page2.page().items().size());
            assertTrue(page2.page().nextCursor().isEmpty());

            var maintenanceOnly = assertInstanceOf(ListUsers.Result.Listed.class, listUsers.execute(
                    new ListUsers.Query(
                            humanAdmin, Optional.of(Role.MAINTENANCE), Optional.empty(), 50, Optional.empty())));
            assertEquals(
                    List.of(u2.userId()),
                    maintenanceOnly.page().items().stream().map(UserAccount::userId).toList());

            var deletedOnly = assertInstanceOf(ListUsers.Result.Listed.class, listUsers.execute(
                    new ListUsers.Query(
                            humanAdmin,
                            Optional.empty(),
                            Optional.of(ListUsers.AccountStateFilter.DELETED),
                            50,
                            Optional.empty())));
            assertEquals(
                    List.of(u3.userId()),
                    deletedOnly.page().items().stream().map(UserAccount::userId).toList());

            var activeOnly = assertInstanceOf(ListUsers.Result.Listed.class, listUsers.execute(
                    new ListUsers.Query(
                            humanAdmin,
                            Optional.empty(),
                            Optional.of(ListUsers.AccountStateFilter.ACTIVE),
                            50,
                            Optional.empty())));
            assertEquals(
                    List.of(u1.userId(), u2.userId()),
                    activeOnly.page().items().stream().map(UserAccount::userId).toList());

            assertInstanceOf(ListUsers.Result.InvalidCursor.class, listUsers.execute(
                    new ListUsers.Query(
                            humanAdmin, Optional.empty(), Optional.empty(), 50, Optional.of("not-a-valid-cursor"))));

            assertThrows(IllegalArgumentException.class, () -> new ListUsers.Query(
                    humanAdmin, Optional.empty(), Optional.empty(), 0, Optional.empty()));
            assertThrows(IllegalArgumentException.class, () -> new ListUsers.Query(
                    humanAdmin, Optional.empty(), Optional.empty(), 201, Optional.empty()));
        }

        @Test
        @DisplayName("GetUser devuelve cuentas activas y borradas para auditoría o NotFound")
        void getUserReturnsActiveDeletedOrNotFound() {
            UserAccount.Active active = registerActiveUser("audit@example.com", "Audit User", UUID.randomUUID());

            var foundActive = assertInstanceOf(
                    GetUser.Result.Found.class,
                    getUser.execute(new GetUser.Query(humanAdmin, active.userId())));
            assertInstanceOf(UserAccount.Active.class, foundActive.account());

            currentInstant.set(T1);
            deleteCurrentUser.execute(new DeleteCurrentUser.Command(
                    new Caller.Human(active.userId(), active.roles())));

            var foundDeleted = assertInstanceOf(
                    GetUser.Result.Found.class,
                    getUser.execute(new GetUser.Query(humanAdmin, active.userId())));
            assertInstanceOf(UserAccount.Deleted.class, foundDeleted.account());

            assertInstanceOf(
                    GetUser.Result.NotFound.class,
                    getUser.execute(new GetUser.Query(humanAdmin, new UserId("usr-unknown"))));
        }

        @Test
        @DisplayName("UpdateUserRoles actualiza cuenta activa, expone current en InvalidState y detecta conflicto optimista")
        void updateUserRolesHandlesSuccessDeletedAndOptimisticLock() {
            UserAccount.Active active = registerActiveUser("roles@example.com", "Roles User", UUID.randomUUID());

            currentInstant.set(T1);
            var updated = assertInstanceOf(
                    UpdateUserRoles.Result.Updated.class,
                    updateUserRoles.execute(new UpdateUserRoles.Command(
                            humanAdmin, active.userId(), RoleSet.of(Role.USER, Role.MAINTENANCE))));
            assertEquals(RoleSet.of(Role.USER, Role.MAINTENANCE), updated.account().roles());
            assertEquals(2L, updated.account().version());
            assertEquals(T1, updated.account().updatedAt());

            assertInstanceOf(
                    UpdateUserRoles.Result.NotFound.class,
                    updateUserRoles.execute(new UpdateUserRoles.Command(
                            humanAdmin, new UserId("usr-missing"), RoleSet.of(Role.ADMIN))));

            UserWriter staleWriter = new UserWriter() {
                @Override
                public CreateRegistrationOutcome createWithRegistration(
                        UserAccount.Active account,
                        UUID idempotencyKey,
                        IdempotencyStore.IdempotencyRecord idempotencyRecord,
                        List<EventDispatcher.OutgoingEvent> events) {
                    return store.createWithRegistration(account, idempotencyKey, idempotencyRecord, events);
                }

                @Override
                public CreateSeededOutcome createSeeded(
                        UserAccount.Active account, List<EventDispatcher.OutgoingEvent> events) {
                    return store.createSeeded(account, events);
                }

                @Override
                public UpdateRolesOutcome updateRoles(
                        UserAccount.Active updatedAccount, RoleSet previousRoles, long expectedVersion) {
                    return store.updateRoles(updatedAccount, previousRoles, expectedVersion - 1L);
                }

                @Override
                public DeleteAccountOutcome deleteAccount(
                        UserAccount.Deleted deletedAccount, EmailAddress releasedEmail, long expectedVersion) {
                    return store.deleteAccount(deletedAccount, releasedEmail, expectedVersion);
                }
            };
            UpdateUserRolesUseCase conflictingUpdate = new UpdateUserRolesUseCase(store, staleWriter, clock);
            assertInstanceOf(
                    UpdateUserRoles.Result.ConcurrentUpdate.class,
                    conflictingUpdate.execute(new UpdateUserRoles.Command(
                            humanAdmin, active.userId(), RoleSet.of(Role.ADMIN))));

            currentInstant.set(T2);
            deleteCurrentUser.execute(new DeleteCurrentUser.Command(
                    new Caller.Human(active.userId(), RoleSet.of(Role.USER, Role.MAINTENANCE))));

            var invalidState = assertInstanceOf(
                    UpdateUserRoles.Result.InvalidState.class,
                    updateUserRoles.execute(new UpdateUserRoles.Command(
                            humanAdmin, active.userId(), RoleSet.of(Role.ADMIN))));
            UserAccount.Deleted current = assertInstanceOf(UserAccount.Deleted.class, invalidState.current());
            assertEquals(active.userId(), current.userId());
            assertEquals(T2, current.deletedAt());
            assertEquals(UserAccount.Action.UPDATE_ROLES, invalidState.action());
            assertEquals("Cannot update roles of a DELETED account.", invalidState.reason());
        }

        @Test
        @DisplayName("Impide degradar o eliminar al último administrador humano activo y lo permite si existe otro")
        void protectsLastActiveHumanAdminOnRoleDemotionAndSelfDelete() {
            UserAccount.Active first = registerActiveUser("admin1@example.com", "Admin One", UUID.randomUUID());
            UserAccount.Active second = registerActiveUser("admin2@example.com", "Admin Two", UUID.randomUUID());

            assertInstanceOf(UpdateUserRoles.Result.Updated.class, updateUserRoles.execute(
                    new UpdateUserRoles.Command(humanAdmin, first.userId(), RoleSet.of(Role.USER, Role.ADMIN))));

            // Con 1 solo admin activo: ni degradarlo ni autoeliminarlo está permitido
            assertInstanceOf(UpdateUserRoles.Result.LastAdminCannotBeRemoved.class, updateUserRoles.execute(
                    new UpdateUserRoles.Command(humanAdmin, first.userId(), RoleSet.of(Role.USER))));
            assertInstanceOf(DeleteCurrentUser.Result.LastAdminCannotBeDeleted.class, deleteCurrentUser.execute(
                    new DeleteCurrentUser.Command(new Caller.Human(first.userId(), RoleSet.of(Role.USER, Role.ADMIN)))));

            // Al promocionar un segundo admin, ya se puede degradar o eliminar el primero
            assertInstanceOf(UpdateUserRoles.Result.Updated.class, updateUserRoles.execute(
                    new UpdateUserRoles.Command(humanAdmin, second.userId(), RoleSet.of(Role.USER, Role.ADMIN))));
            assertInstanceOf(UpdateUserRoles.Result.Updated.class, updateUserRoles.execute(
                    new UpdateUserRoles.Command(humanAdmin, first.userId(), RoleSet.of(Role.USER))));

            // Ahora second es el único admin activo: no se puede dar de baja
            assertInstanceOf(DeleteCurrentUser.Result.LastAdminCannotBeDeleted.class, deleteCurrentUser.execute(
                    new DeleteCurrentUser.Command(new Caller.Human(second.userId(), RoleSet.of(Role.USER, Role.ADMIN)))));
        }
    }

    @Nested
    @DisplayName("Siembra idempotente de usuarios (SeedUsers)")
    final class Seeding {

        @Test
        @DisplayName("Siembra cuentas una sola vez, publica UserRegistered y omite en ejecuciones repetidas")
        void seedsUsersIdempotentlyAndDispatchesEventsOnlyOnCreation() {
            UserSeedSource seedSource = new IdentityTestFakes.FixedUserSeedSource(List.of(
                    new UserSeedSource.SeedUser(
                            new UserId("usr-demo-user"),
                            new EmailAddress("user@urbanmove.local"),
                            new FullName("Demo User"),
                            RoleSet.of(Role.USER)),
                    new UserSeedSource.SeedUser(
                            new UserId("usr-demo-tech"),
                            new EmailAddress("tech@urbanmove.local"),
                            new FullName("Demo Technician"),
                            RoleSet.of(Role.MAINTENANCE)),
                    new UserSeedSource.SeedUser(
                            new UserId("usr-demo-admin"),
                            new EmailAddress("admin@urbanmove.local"),
                            new FullName("Demo Admin"),
                            RoleSet.of(Role.USER, Role.ADMIN))));

            SeedUsersUseCase seedUsers = new SeedUsersUseCase(
                    seedSource, store, store, passwordHasher, eventDispatcher, UUID::randomUUID, clock);

            SeedUsers.Result firstRun = seedUsers.execute(new SeedUsers.Command(VALID_PASSWORD, CORRELATION_ID));
            assertEquals(new SeedUsers.Result(3, 0), firstRun);
            assertEquals(3, eventDispatcher.dispatched().size());

            List<Role> publishedRoles = eventDispatcher.dispatched().stream()
                    .map(e -> ((DomainEvent.UserRegistered) e.event()).role())
                    .toList();
            assertEquals(List.of(Role.USER, Role.MAINTENANCE, Role.ADMIN), publishedRoles);

            SeedUsers.Result secondRun = seedUsers.execute(new SeedUsers.Command(VALID_PASSWORD, CORRELATION_ID));
            assertEquals(new SeedUsers.Result(0, 3), secondRun);
            assertEquals(3, eventDispatcher.dispatched().size());

            var login = assertInstanceOf(
                    AuthenticateUser.Result.Authenticated.class,
                    authenticateUser.execute(new AuthenticateUser.Command(
                            new EmailAddress("admin@urbanmove.local"),
                            new RawPassword(VALID_PASSWORD.value()))));
            assertEquals(new UserId("usr-demo-admin"), login.account().userId());
        }

        @Test
        @DisplayName("Cuenta como omitido si createSeeded devuelve AlreadyExists en una carrera")
        void countsSkippedWhenWriterReportsAlreadyExists() {
            registerActiveUser("taken@urbanmove.local", "Existing User", UUID.randomUUID());
            UserSeedSource seedSource = new IdentityTestFakes.FixedUserSeedSource(List.of(
                    new UserSeedSource.SeedUser(
                            new UserId("usr-seed-conflict"),
                            new EmailAddress("taken@urbanmove.local"),
                            new FullName("Seed Conflict"),
                            RoleSet.of(Role.USER))));

            SeedUsersUseCase seedUsers = new SeedUsersUseCase(
                    seedSource, store, store, passwordHasher, eventDispatcher, UUID::randomUUID, clock);

            SeedUsers.Result result = seedUsers.execute(new SeedUsers.Command(VALID_PASSWORD, CORRELATION_ID));
            assertEquals(new SeedUsers.Result(0, 1), result);
            assertEquals(1, eventDispatcher.dispatched().size());
        }
    }

    @Nested
    @DisplayName("Guardias de inyección de dependencias (D6)")
    final class ConstructorNullGuards {

        @Test
        @DisplayName("Los constructores de casos de uso rechazan dependencias nulas")
        void useCaseConstructorsRejectNullDependencies() {
            assertThrows(NullPointerException.class, () -> new GetCurrentUserUseCase(null));
            assertThrows(NullPointerException.class, () -> new ListUsersUseCase(null));
            assertThrows(NullPointerException.class, () -> new GetUserUseCase(null));
            assertThrows(NullPointerException.class, () -> new DeleteCurrentUserUseCase(null, store, clock));
            assertThrows(NullPointerException.class, () -> new UpdateUserRolesUseCase(store, null, clock));
            assertThrows(NullPointerException.class, () -> new AuthenticateUserUseCase(store, passwordHasher, null, clock));
            assertThrows(NullPointerException.class, () -> new RegisterUserUseCase(
                    null, store, store, passwordHasher, eventDispatcher,
                    () -> new UserId("usr-1"), UUID::randomUUID, clock));
            assertThrows(NullPointerException.class, () -> new SeedUsersUseCase(
                    null, store, store, passwordHasher, eventDispatcher, UUID::randomUUID, clock));
        }
    }
}
