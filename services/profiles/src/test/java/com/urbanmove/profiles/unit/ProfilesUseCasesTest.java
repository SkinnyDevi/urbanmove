package com.urbanmove.profiles.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.profiles.architecture.model.ProfilePatches;
import com.urbanmove.profiles.architecture.model.access.Caller;
import com.urbanmove.profiles.architecture.model.access.Role;
import com.urbanmove.profiles.architecture.model.access.RoleSet;
import com.urbanmove.profiles.architecture.model.access.ServiceId;
import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import com.urbanmove.profiles.architecture.ports.in.events.ApplyUserRegistered;
import com.urbanmove.profiles.architecture.ports.in.profile.DeleteMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetMyProfile;
import com.urbanmove.profiles.architecture.ports.in.profile.GetProfileByUserId;
import com.urbanmove.profiles.architecture.ports.in.profile.UpdateMyProfile;
import com.urbanmove.profiles.architecture.ports.out.Lookup;
import com.urbanmove.profiles.architecture.ports.out.persistence.ProfileWriter;
import com.urbanmove.profiles.architecture.usecases.events.ApplyUserRegisteredUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.DeleteMyProfileUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.GetMyProfileUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.GetProfileByUserIdUseCase;
import com.urbanmove.profiles.architecture.usecases.profile.UpdateMyProfileUseCase;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Tests unitarios de los cinco casos de uso de profiles. */
@DisplayName("Casos de uso de profiles")
final class ProfilesUseCasesTest {

    private static final UserId USER_ID = new UserId("usr-0007");
    private static final EmailAddress EMAIL = new EmailAddress("laura@example.com");
    private static final FullName FULL_NAME = new FullName("Laura Santana");
    private static final Caller HUMAN_USER = new Caller.Human(USER_ID, RoleSet.of(Role.USER));
    private static final Caller HUMAN_ADMIN =
            new Caller.Human(new UserId("usr-admin"), RoleSet.of(Role.ADMIN));
    private static final Caller HUMAN_MAINTENANCE =
            new Caller.Human(new UserId("usr-mnt"), RoleSet.of(Role.MAINTENANCE));
    private static final Caller SERVICE_ADMIN =
            new Caller.Service(new ServiceId("svc-relay"), RoleSet.of(Role.ADMIN));
    private static final Caller SERVICE_USER =
            new Caller.Service(new ServiceId("svc-relay"), RoleSet.of(Role.USER));
    private static final Instant T0 = Instant.parse("2026-11-15T08:55:01Z");
    private static final Instant T1 = Instant.parse("2026-11-15T09:10:00Z");
    private static final Instant T2 = Instant.parse("2026-11-15T10:00:00Z");

    private InMemoryProfilesStore store;
    private FakeZoneCatalog zoneCatalog;
    private AtomicReference<Instant> nowRef;
    private Clock clock;

    private GetMyProfileUseCase getMyProfile;
    private UpdateMyProfileUseCase updateMyProfile;
    private DeleteMyProfileUseCase deleteMyProfile;
    private GetProfileByUserIdUseCase getProfileByUserId;
    private ApplyUserRegisteredUseCase applyUserRegistered;

    @BeforeEach
    void setUp() {
        store = new InMemoryProfilesStore();
        zoneCatalog = new FakeZoneCatalog().withZones("tafira", "centro");
        nowRef = new AtomicReference<>(T0);
        clock = new MutableClock(nowRef);

        getMyProfile = new GetMyProfileUseCase(store);
        updateMyProfile = new UpdateMyProfileUseCase(store, store, zoneCatalog, clock);
        deleteMyProfile = new DeleteMyProfileUseCase(store, store, clock);
        getProfileByUserId = new GetProfileByUserIdUseCase(store);
        applyUserRegistered = new ApplyUserRegisteredUseCase(store, store, store, clock);
    }

    @Nested
    @DisplayName("GetMyProfileUseCase")
    final class GetMyProfileTests {

        @Test
        @DisplayName("Devuelve el perfil activo del usuario autenticado")
        void returnsActiveProfile() {
            Profile.Active active = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);
            store.seed(active);

            var result = getMyProfile.execute(new GetMyProfile.Query(HUMAN_USER));
            var found = assertInstanceOf(GetMyProfile.Result.Found.class, result);
            assertEquals(active, found.profile());
        }

        @Test
        @DisplayName("Devuelve NotFound cuando el perfil aún no existe")
        void returnsNotFoundWhenMissing() {
            var result = getMyProfile.execute(new GetMyProfile.Query(HUMAN_USER));
            assertInstanceOf(GetMyProfile.Result.NotFound.class, result);
        }

        @Test
        @DisplayName("Devuelve NotFound cuando el perfil ya fue dado de baja lógica")
        void returnsNotFoundWhenDeleted() {
            store.seed(Profile.tombstone(USER_ID, T0));

            var result = getMyProfile.execute(new GetMyProfile.Query(HUMAN_USER));
            assertInstanceOf(GetMyProfile.Result.NotFound.class, result);
        }

        @Test
        @DisplayName("Rechaza con Forbidden a roles sin USER y a cuentas de servicio")
        void rejectsNonUserOrServiceCaller() {
            assertInstanceOf(
                    GetMyProfile.Result.Forbidden.class,
                    getMyProfile.execute(new GetMyProfile.Query(HUMAN_ADMIN)));
            assertInstanceOf(
                    GetMyProfile.Result.Forbidden.class,
                    getMyProfile.execute(new GetMyProfile.Query(HUMAN_MAINTENANCE)));
            assertInstanceOf(
                    GetMyProfile.Result.Forbidden.class,
                    getMyProfile.execute(new GetMyProfile.Query(SERVICE_USER)));
        }
    }

    @Nested
    @DisplayName("UpdateMyProfileUseCase")
    final class UpdateMyProfileTests {

        @Test
        @DisplayName("Aplica actualización parcial, valida homeZoneId e incrementa la versión")
        void appliesPartialUpdateAndValidatesHomeZone() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            nowRef.set(T1);

            ProfilePatch patch = ProfilePatches.builder()
                    .fullName(new FullName("Laura Santana Pérez"))
                    .phone(new PhoneNumber("+34 612 345 678"))
                    .preferredVehicleType(VehicleType.SCOOTER)
                    .homeZoneId(new ZoneId("tafira"))
                    .notificationsEnabled(false)
                    .build();

            var result = updateMyProfile.execute(new UpdateMyProfile.Command(HUMAN_USER, 1L, patch));
            var updated = assertInstanceOf(UpdateMyProfile.Result.Updated.class, result).profile();

            assertEquals(1, zoneCatalog.invocations());
            assertEquals(2L, updated.version());
            assertEquals(new FullName("Laura Santana Pérez"), updated.fullName());
            assertEquals(Optional.of(new PhoneNumber("+34 612 345 678")), updated.phone());
            assertEquals(Optional.of(VehicleType.SCOOTER), updated.preferredVehicleType());
            assertEquals(Optional.of(new ZoneId("tafira")), updated.homeZoneId());
            assertFalse(updated.notificationsEnabled());
            assertEquals(T1, updated.updatedAt());
        }

        @Test
        @DisplayName("Borra campos opcionales con Clear sin consultar ZoneCatalog")
        void clearsOptionalFieldsWithoutCallingZones() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            nowRef.set(T1);
            updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER,
                    1L,
                    ProfilePatches.builder()
                            .phone(new PhoneNumber("+34 612 345 678"))
                            .preferredVehicleType(VehicleType.BIKE)
                            .homeZoneId(new ZoneId("tafira"))
                            .build()));
            assertEquals(1, zoneCatalog.invocations());

            nowRef.set(T2);
            ProfilePatch clearPatch = ProfilePatches.builder()
                    .clearPhone()
                    .clearPreferredVehicleType()
                    .clearHomeZoneId()
                    .build();
            var result = updateMyProfile.execute(new UpdateMyProfile.Command(HUMAN_USER, 2L, clearPatch));
            var updated = assertInstanceOf(UpdateMyProfile.Result.Updated.class, result).profile();

            assertEquals(1, zoneCatalog.invocations());
            assertEquals(Optional.empty(), updated.phone());
            assertEquals(Optional.empty(), updated.preferredVehicleType());
            assertEquals(Optional.empty(), updated.homeZoneId());
            assertEquals(3L, updated.version());
        }

        @Test
        @DisplayName("Devuelve UnknownZone si homeZoneId no existe en zones y no modifica el perfil")
        void returnsUnknownZoneWhenZoneDoesNotExist() {
            Profile.Active initial = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);
            store.seed(initial);

            ZoneId missingZone = new ZoneId("unknown-zone");
            var result = updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 1L, ProfilePatches.builder().homeZoneId(missingZone).build()));

            var unknown = assertInstanceOf(UpdateMyProfile.Result.UnknownZone.class, result);
            assertEquals(missingZone, unknown.zoneId());
            assertEquals(1, zoneCatalog.invocations());
            assertEquals(new Lookup.Found<>(initial), store.findById(USER_ID));
        }

        @Test
        @DisplayName("Devuelve ZonesUnavailable si zones no responde y mantiene intacta la versión")
        void returnsZonesUnavailableWithoutMutatingProfile() {
            Profile.Active initial = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);
            store.seed(initial);
            zoneCatalog.setUnavailable(true);

            var result = updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 1L, ProfilePatches.builder().homeZoneId(new ZoneId("tafira")).build()));

            assertInstanceOf(UpdateMyProfile.Result.ZonesUnavailable.class, result);
            assertEquals(1, zoneCatalog.invocations());
            assertEquals(new Lookup.Found<>(initial), store.findById(USER_ID));
        }

        @Test
        @DisplayName("Devuelve ConcurrentUpdate con versión obsoleta sin llamar a zones")
        void returnsConcurrentUpdateOnStaleVersionWithoutCallingZones() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));

            var result = updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 99L, ProfilePatches.builder().homeZoneId(new ZoneId("tafira")).build()));

            assertInstanceOf(UpdateMyProfile.Result.ConcurrentUpdate.class, result);
            assertEquals(0, zoneCatalog.invocations());
        }

        @Test
        @DisplayName("Devuelve ConcurrentUpdate cuando falla la escritura condicional por carrera")
        void returnsConcurrentUpdateWhenWriterDetectsConcurrentModification() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            ProfileWriter racingWriter = new ProfileWriter() {
                @Override
                public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
                    return new UpdateOutcome.ConcurrentUpdate();
                }

                @Override
                public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
                    return store.deleteActive(deleted, expectedVersion);
                }

                @Override
                public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
                    return store.createTombstone(tombstone);
                }

                @Override
                public CreateFromEventOutcome createFromEvent(
                        Profile.Active profile, UUID eventId, Instant processedAt) {
                    return store.createFromEvent(profile, eventId, processedAt);
                }
            };
            var useCase = new UpdateMyProfileUseCase(store, racingWriter, zoneCatalog, clock);

            var result = useCase.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 1L, ProfilePatches.builder().fullName(new FullName("Other")).build()));

            assertInstanceOf(UpdateMyProfile.Result.ConcurrentUpdate.class, result);
        }

        @Test
        @DisplayName("Devuelve InvalidState con el agregado actual sobre un perfil DELETED sin llamar a zones")
        void returnsInvalidStateOnDeletedProfileWithoutCallingZones() {
            Profile.Deleted deleted = Profile.tombstone(USER_ID, T0);
            store.seed(deleted);

            var result = updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 1L, ProfilePatches.builder().homeZoneId(new ZoneId("tafira")).build()));

            var invalid = assertInstanceOf(UpdateMyProfile.Result.InvalidState.class, result);
            assertEquals(deleted, invalid.current());
            assertEquals(Profile.Action.UPDATE_PROFILE, invalid.action());
            assertEquals("Cannot update a profile in state DELETED.", invalid.reason());
            assertEquals(0, zoneCatalog.invocations());
        }

        @Test
        @DisplayName("Devuelve NotFound si el perfil no existe y Forbidden si el caller no es humano USER")
        void returnsNotFoundAndForbidden() {
            assertInstanceOf(
                    UpdateMyProfile.Result.NotFound.class,
                    updateMyProfile.execute(
                            new UpdateMyProfile.Command(HUMAN_USER, 1L, ProfilePatches.empty())));
            assertInstanceOf(
                    UpdateMyProfile.Result.Forbidden.class,
                    updateMyProfile.execute(
                            new UpdateMyProfile.Command(HUMAN_ADMIN, 1L, ProfilePatches.empty())));
            assertInstanceOf(
                    UpdateMyProfile.Result.Forbidden.class,
                    updateMyProfile.execute(
                            new UpdateMyProfile.Command(SERVICE_USER, 1L, ProfilePatches.empty())));
        }
    }

    @Nested
    @DisplayName("DeleteMyProfileUseCase")
    final class DeleteMyProfileTests {

        @Test
        @DisplayName("Da de baja lógica un perfil activo y elimina los datos personales")
        void deletesActiveProfile() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            nowRef.set(T1);

            var result = deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_USER));
            assertInstanceOf(DeleteMyProfile.Result.Deleted.class, result);

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var deleted = assertInstanceOf(Profile.Deleted.class, stored.value());
            assertEquals(2L, deleted.version());
            assertEquals(T0, deleted.createdAt());
            assertEquals(T1, deleted.deletedAt());
        }

        @Test
        @DisplayName("Repetir DELETE sobre un perfil ya borrado devuelve AlreadyDeleted sin alterar deletedAt")
        void repeatedDeletePreservesDeletedAt() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            nowRef.set(T1);
            assertInstanceOf(
                    DeleteMyProfile.Result.Deleted.class,
                    deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_USER)));

            nowRef.set(T2);
            assertInstanceOf(
                    DeleteMyProfile.Result.AlreadyDeleted.class,
                    deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_USER)));

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var deleted = assertInstanceOf(Profile.Deleted.class, stored.value());
            assertEquals(T1, deleted.deletedAt());
            assertEquals(2L, deleted.version());
        }

        @Test
        @DisplayName("Crea una lápida DELETED si DELETE llega antes que UserRegistered")
        void createsTombstoneWhenProfileNotYetRegistered() {
            var result = deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_USER));
            assertInstanceOf(DeleteMyProfile.Result.TombstoneCreated.class, result);

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var tombstone = assertInstanceOf(Profile.Deleted.class, stored.value());
            assertEquals(1L, tombstone.version());
            assertEquals(T0, tombstone.deletedAt());
        }

        @Test
        @DisplayName("Resuelve por reintento acotado la carrera con UserRegistered entre lectura y escritura")
        void retriesAndDeletesWhenUserRegisteredArrivesConcurrently() {
            AtomicBoolean injectedRace = new AtomicBoolean(false);
            ProfileWriter racingWriter = new ProfileWriter() {
                @Override
                public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
                    return store.update(updated, expectedVersion);
                }

                @Override
                public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
                    return store.deleteActive(deleted, expectedVersion);
                }

                @Override
                public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
                    if (injectedRace.compareAndSet(false, true)) {
                        applyUserRegistered.execute(new ApplyUserRegistered.Command(
                                UUID.randomUUID(), USER_ID, EMAIL, FULL_NAME));
                    }
                    return store.createTombstone(tombstone);
                }

                @Override
                public CreateFromEventOutcome createFromEvent(
                        Profile.Active profile, UUID eventId, Instant processedAt) {
                    return store.createFromEvent(profile, eventId, processedAt);
                }
            };
            nowRef.set(T1);
            var useCase = new DeleteMyProfileUseCase(store, racingWriter, clock);

            var result = useCase.execute(new DeleteMyProfile.Command(HUMAN_USER));
            assertInstanceOf(DeleteMyProfile.Result.Deleted.class, result);

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var deleted = assertInstanceOf(Profile.Deleted.class, stored.value());
            assertEquals(2L, deleted.version());
        }

        @Test
        @DisplayName("Resuelve por reintento acotado un DELETE concurrente sobre el mismo perfil activo")
        void retriesAndReturnsAlreadyDeletedOnConcurrentDelete() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            AtomicBoolean injectedConcurrentDelete = new AtomicBoolean(false);
            ProfileWriter racingWriter = new ProfileWriter() {
                @Override
                public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
                    return store.update(updated, expectedVersion);
                }

                @Override
                public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
                    if (injectedConcurrentDelete.compareAndSet(false, true)) {
                        store.deleteActive(new Profile.Deleted(USER_ID, 2L, T0, T1, T1), 1L);
                    }
                    return store.deleteActive(deleted, expectedVersion);
                }

                @Override
                public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
                    return store.createTombstone(tombstone);
                }

                @Override
                public CreateFromEventOutcome createFromEvent(
                        Profile.Active profile, UUID eventId, Instant processedAt) {
                    return store.createFromEvent(profile, eventId, processedAt);
                }
            };
            nowRef.set(T2);
            var useCase = new DeleteMyProfileUseCase(store, racingWriter, clock);

            assertInstanceOf(
                    DeleteMyProfile.Result.AlreadyDeleted.class,
                    useCase.execute(new DeleteMyProfile.Command(HUMAN_USER)));
        }

        @Test
        @DisplayName("Lanza IllegalStateException tras agotar los 5 reintentos por contención continua")
        void throwsIllegalStateExceptionAfterExhaustingFiveRetries() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));
            AtomicInteger attempts = new AtomicInteger();
            ProfileWriter alwaysConflictingWriter = new ProfileWriter() {
                @Override
                public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
                    return store.update(updated, expectedVersion);
                }

                @Override
                public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
                    attempts.incrementAndGet();
                    return new DeleteActiveOutcome.ConcurrentUpdate();
                }

                @Override
                public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
                    return store.createTombstone(tombstone);
                }

                @Override
                public CreateFromEventOutcome createFromEvent(
                        Profile.Active profile, UUID eventId, Instant processedAt) {
                    return store.createFromEvent(profile, eventId, processedAt);
                }
            };
            var useCase = new DeleteMyProfileUseCase(store, alwaysConflictingWriter, clock);

            IllegalStateException exception = assertThrows(
                    IllegalStateException.class,
                    () -> useCase.execute(new DeleteMyProfile.Command(HUMAN_USER)));
            assertEquals(5, attempts.get());
            assertEquals(
                    "Could not delete profile after 5 concurrent update attempts",
                    exception.getMessage());
        }

        @Test
        @DisplayName("Rechaza con Forbidden a invocadores que no sean humanos con rol USER")
        void rejectsForbiddenCallers() {
            assertInstanceOf(
                    DeleteMyProfile.Result.Forbidden.class,
                    deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_ADMIN)));
            assertInstanceOf(
                    DeleteMyProfile.Result.Forbidden.class,
                    deleteMyProfile.execute(new DeleteMyProfile.Command(SERVICE_USER)));
        }
    }

    @Nested
    @DisplayName("GetProfileByUserIdUseCase")
    final class GetProfileByUserIdTests {

        @Test
        @DisplayName("Permite a un administrador humano consultar perfiles activos y dados de baja")
        void allowsHumanAdminToInspectActiveAndDeletedProfiles() {
            Profile.Active active = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);
            store.seed(active);

            var activeResult = getProfileByUserId.execute(
                    new GetProfileByUserId.Query(HUMAN_ADMIN, USER_ID));
            assertEquals(
                    active,
                    assertInstanceOf(GetProfileByUserId.Result.Found.class, activeResult).profile());

            Profile.Deleted deleted = Profile.tombstone(new UserId("usr-0008"), T0);
            store.seed(deleted);
            var deletedResult = getProfileByUserId.execute(
                    new GetProfileByUserId.Query(HUMAN_ADMIN, deleted.userId()));
            assertEquals(
                    deleted,
                    assertInstanceOf(GetProfileByUserId.Result.Found.class, deletedResult).profile());
        }

        @Test
        @DisplayName("Devuelve NotFound cuando no existe el userId solicitado")
        void returnsNotFoundForUnknownUserId() {
            var result = getProfileByUserId.execute(
                    new GetProfileByUserId.Query(HUMAN_ADMIN, new UserId("usr-missing")));
            assertInstanceOf(GetProfileByUserId.Result.NotFound.class, result);
        }

        @Test
        @DisplayName("Rechaza con Forbidden a tokens de servicio (incluso con rol ADMIN) y no administradores")
        void forbidsServiceTokensAndNonAdmins() {
            store.seed(Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0));

            assertInstanceOf(
                    GetProfileByUserId.Result.Forbidden.class,
                    getProfileByUserId.execute(new GetProfileByUserId.Query(SERVICE_ADMIN, USER_ID)));
            assertInstanceOf(
                    GetProfileByUserId.Result.Forbidden.class,
                    getProfileByUserId.execute(new GetProfileByUserId.Query(HUMAN_USER, USER_ID)));
            assertInstanceOf(
                    GetProfileByUserId.Result.Forbidden.class,
                    getProfileByUserId.execute(new GetProfileByUserId.Query(HUMAN_MAINTENANCE, USER_ID)));
        }
    }

    @Nested
    @DisplayName("ApplyUserRegisteredUseCase")
    final class ApplyUserRegisteredTests {

        @Test
        @DisplayName("Crea el perfil inicial y descarta redeliveries con el mismo eventId")
        void createsProfileOnceAndIgnoresDuplicateEvent() {
            UUID eventId = UUID.randomUUID();
            var command = new ApplyUserRegistered.Command(eventId, USER_ID, EMAIL, FULL_NAME);

            var first = applyUserRegistered.execute(command);
            var applied = assertInstanceOf(ApplyUserRegistered.Result.Applied.class, first);
            assertEquals(USER_ID, applied.profile().userId());
            assertEquals(EMAIL, applied.profile().email());
            assertEquals(FULL_NAME, applied.profile().fullName());
            assertEquals(1L, applied.profile().version());
            assertTrue(store.exists(eventId));

            var duplicate = applyUserRegistered.execute(command);
            assertInstanceOf(ApplyUserRegistered.Result.Duplicate.class, duplicate);
            assertEquals(1, store.processedCount());
        }

        @Test
        @DisplayName("No sobrescribe las ediciones del usuario si llega otro evento UserRegistered")
        void doesNotOverwriteUserEdits() {
            UUID firstEventId = UUID.randomUUID();
            applyUserRegistered.execute(
                    new ApplyUserRegistered.Command(firstEventId, USER_ID, EMAIL, FULL_NAME));

            nowRef.set(T1);
            FullName editedName = new FullName("Laura Editada");
            updateMyProfile.execute(new UpdateMyProfile.Command(
                    HUMAN_USER, 1L, ProfilePatches.builder().fullName(editedName).build()));

            UUID secondEventId = UUID.randomUUID();
            var secondResult = applyUserRegistered.execute(
                    new ApplyUserRegistered.Command(secondEventId, USER_ID, EMAIL, FULL_NAME));

            assertInstanceOf(ApplyUserRegistered.Result.AlreadyExists.class, secondResult);
            assertTrue(store.exists(secondEventId));

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var active = assertInstanceOf(Profile.Active.class, stored.value());
            assertEquals(editedName, active.fullName());
            assertEquals(2L, active.version());
        }

        @Test
        @DisplayName("Una lápida DELETED impide resucitar PII cuando UserRegistered llega con retraso")
        void tombstonePreventsPiiResurrectionOnDelayedEvent() {
            assertInstanceOf(
                    DeleteMyProfile.Result.TombstoneCreated.class,
                    deleteMyProfile.execute(new DeleteMyProfile.Command(HUMAN_USER)));

            UUID delayedEventId = UUID.randomUUID();
            nowRef.set(T1);
            var result = applyUserRegistered.execute(
                    new ApplyUserRegistered.Command(delayedEventId, USER_ID, EMAIL, FULL_NAME));

            assertInstanceOf(ApplyUserRegistered.Result.IgnoredDeleted.class, result);
            assertTrue(store.exists(delayedEventId));

            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            var deleted = assertInstanceOf(Profile.Deleted.class, stored.value());
            assertEquals(T0, deleted.deletedAt());
        }

        @Test
        @DisplayName("Si createFromEvent choca con una lápida concurrente, marca el evento y devuelve IgnoredDeleted")
        void handlesConcurrentTombstoneCreatedDuringEventApplication() {
            AtomicBoolean injectedTombstone = new AtomicBoolean(false);
            ProfileWriter racingWriter = new ProfileWriter() {
                @Override
                public UpdateOutcome update(Profile.Active updated, long expectedVersion) {
                    return store.update(updated, expectedVersion);
                }

                @Override
                public DeleteActiveOutcome deleteActive(Profile.Deleted deleted, long expectedVersion) {
                    return store.deleteActive(deleted, expectedVersion);
                }

                @Override
                public CreateTombstoneOutcome createTombstone(Profile.Deleted tombstone) {
                    return store.createTombstone(tombstone);
                }

                @Override
                public CreateFromEventOutcome createFromEvent(
                        Profile.Active profile, UUID eventId, Instant processedAt) {
                    if (injectedTombstone.compareAndSet(false, true)) {
                        store.createTombstone(Profile.tombstone(USER_ID, T0));
                    }
                    return store.createFromEvent(profile, eventId, processedAt);
                }
            };
            var useCase = new ApplyUserRegisteredUseCase(store, racingWriter, store, clock);
            UUID eventId = UUID.randomUUID();

            var result = useCase.execute(
                    new ApplyUserRegistered.Command(eventId, USER_ID, EMAIL, FULL_NAME));

            assertInstanceOf(ApplyUserRegistered.Result.IgnoredDeleted.class, result);
            assertTrue(store.exists(eventId));
            var stored = assertInstanceOf(Lookup.Found.class, store.findById(USER_ID));
            assertInstanceOf(Profile.Deleted.class, stored.value());
        }
    }

    @Test
    @DisplayName("Los constructores de casos de uso validan dependencias nulas al arrancar (ADR-008 D6)")
    void useCaseConstructorsRejectNullDependencies() {
        assertThrows(NullPointerException.class, () -> new GetMyProfileUseCase(null));
        assertThrows(NullPointerException.class, () -> new GetProfileByUserIdUseCase(null));
        assertThrows(NullPointerException.class, () -> new DeleteMyProfileUseCase(null, store, clock));
        assertThrows(NullPointerException.class, () -> new DeleteMyProfileUseCase(store, null, clock));
        assertThrows(NullPointerException.class, () -> new DeleteMyProfileUseCase(store, store, null));
        assertThrows(
                NullPointerException.class,
                () -> new UpdateMyProfileUseCase(null, store, zoneCatalog, clock));
        assertThrows(
                NullPointerException.class,
                () -> new UpdateMyProfileUseCase(store, null, zoneCatalog, clock));
        assertThrows(
                NullPointerException.class,
                () -> new UpdateMyProfileUseCase(store, store, null, clock));
        assertThrows(
                NullPointerException.class,
                () -> new UpdateMyProfileUseCase(store, store, zoneCatalog, null));
        assertThrows(
                NullPointerException.class,
                () -> new ApplyUserRegisteredUseCase(null, store, store, clock));
        assertThrows(
                NullPointerException.class,
                () -> new ApplyUserRegisteredUseCase(store, null, store, clock));
        assertThrows(
                NullPointerException.class,
                () -> new ApplyUserRegisteredUseCase(store, store, null, clock));
        assertThrows(
                NullPointerException.class,
                () -> new ApplyUserRegisteredUseCase(store, store, store, null));
    }

    /** Reloj mutable para pruebas deterministas sin depender del reloj del sistema. */
    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> current;

        private MutableClock(AtomicReference<Instant> current) {
            this.current = current;
        }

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
            return current.get();
        }
    }
}
