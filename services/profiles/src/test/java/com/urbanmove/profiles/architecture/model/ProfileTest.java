package com.urbanmove.profiles.architecture.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PatchField;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;

import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests unitarios del agregado Profile, su matriz estado × acción, parches e invariantes. */
@DisplayName("Agregado Profile")
final class ProfileTest {

    private static final UserId USER_ID = new UserId("usr-0007");
    private static final EmailAddress EMAIL = new EmailAddress("laura@example.com");
    private static final FullName FULL_NAME = new FullName("Laura Santana");
    private static final Instant T0 = Instant.parse("2026-11-15T08:55:01Z");
    private static final Instant T1 = Instant.parse("2026-11-15T09:10:00Z");

    @Nested
    @DisplayName("Matriz completa estado × acción")
    final class StateMatrix {

        static Stream<Arguments> stateActionMatrix() {
            return Stream.of(
                    Arguments.of("ACTIVE", Profile.Action.UPDATE_PROFILE, "ACTIVE"),
                    Arguments.of("ACTIVE", Profile.Action.DELETE_PROFILE, "DELETED"),
                    Arguments.of("DELETED", Profile.Action.UPDATE_PROFILE, "REJECTED"),
                    Arguments.of("DELETED", Profile.Action.DELETE_PROFILE, "REJECTED"));
        }

        @ParameterizedTest(name = "{0} --{1}--> {2}")
        @MethodSource("stateActionMatrix")
        @DisplayName("Ejecuta o rechaza cada combinación estado × acción según la máquina de estados")
        void evaluatesFullStateActionMatrix(
                String initialState, Profile.Action action, String expectedOutcome) {
            Profile profile = "ACTIVE".equals(initialState)
                    ? Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0)
                    : Profile.tombstone(USER_ID, T0);
            ProfilePatch patch = ProfilePatches.builder()
                    .fullName(new FullName("Laura Santana Pérez"))
                    .build();

            TransitionResult<? extends Profile, Profile.Action> result = switch (action) {
                case UPDATE_PROFILE -> profile.applyPatch(patch, T1);
                case DELETE_PROFILE -> profile.delete(T1);
            };

            switch (expectedOutcome) {
                case "ACTIVE" -> {
                    var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
                    var active = assertInstanceOf(Profile.Active.class, transitioned.value());
                    assertEquals(2L, active.version());
                    assertEquals(T1, active.updatedAt());
                }
                case "DELETED" -> {
                    var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
                    var deleted = assertInstanceOf(Profile.Deleted.class, transitioned.value());
                    assertEquals(2L, deleted.version());
                    assertEquals(T0, deleted.createdAt());
                    assertEquals(T1, deleted.updatedAt());
                    assertEquals(T1, deleted.deletedAt());
                }
                case "REJECTED" -> {
                    var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
                    assertEquals(action, rejected.action());
                    if (action == Profile.Action.UPDATE_PROFILE) {
                        assertEquals("Cannot update a profile in state DELETED.", rejected.reason());
                    } else {
                        assertEquals("Profile is already DELETED.", rejected.reason());
                    }
                }
                default -> throw new IllegalStateException("Unexpected expectedOutcome: " + expectedOutcome);
            }
        }
    }

    @Nested
    @DisplayName("Fábricas, parches e invariantes")
    final class FactoriesPatchesAndInvariants {

        @Test
        @DisplayName("fromRegistration crea un perfil activo en versión 1 con notificaciones activadas")
        void fromRegistrationInitializesActiveProfile() {
            Profile.Active profile = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);

            assertEquals(USER_ID, profile.userId());
            assertEquals(EMAIL, profile.email());
            assertEquals(FULL_NAME, profile.fullName());
            assertEquals(Optional.empty(), profile.phone());
            assertEquals(Optional.empty(), profile.preferredVehicleType());
            assertEquals(Optional.empty(), profile.homeZoneId());
            assertTrue(profile.notificationsEnabled());
            assertEquals(1L, profile.version());
            assertEquals(T0, profile.createdAt());
            assertEquals(T0, profile.updatedAt());
        }

        @Test
        @DisplayName("tombstone crea una lápida DELETED en versión 1 sin datos personales")
        void tombstoneInitializesDeletedProfile() {
            Profile.Deleted tombstone = Profile.tombstone(USER_ID, T0);

            assertEquals(USER_ID, tombstone.userId());
            assertEquals(1L, tombstone.version());
            assertEquals(T0, tombstone.createdAt());
            assertEquals(T0, tombstone.updatedAt());
            assertEquals(T0, tombstone.deletedAt());
        }

        @Test
        @DisplayName("applyPatch respeta PatchField Unchanged, Set y Clear y sube la versión")
        void applyPatchAppliesSetUnchangedAndClearSemantics() {
            Profile.Active initial = Profile.fromRegistration(USER_ID, EMAIL, FULL_NAME, T0);
            ProfilePatch setPatch = ProfilePatches.builder()
                    .fullName(new FullName("Laura S."))
                    .phone(new PhoneNumber("+34 612 345 678"))
                    .preferredVehicleType(VehicleType.SCOOTER)
                    .homeZoneId(new ZoneId("tafira"))
                    .notificationsEnabled(false)
                    .build();

            var firstTransition = assertInstanceOf(
                    TransitionResult.Transitioned.class, initial.applyPatch(setPatch, T1));
            Profile.Active afterSet = (Profile.Active) firstTransition.value();

            assertEquals(new FullName("Laura S."), afterSet.fullName());
            assertEquals(Optional.of(new PhoneNumber("+34 612 345 678")), afterSet.phone());
            assertEquals(Optional.of(VehicleType.SCOOTER), afterSet.preferredVehicleType());
            assertEquals(Optional.of(new ZoneId("tafira")), afterSet.homeZoneId());
            assertFalse(afterSet.notificationsEnabled());
            assertEquals(2L, afterSet.version());
            assertEquals(T0, afterSet.createdAt());
            assertEquals(T1, afterSet.updatedAt());

            Instant t2 = Instant.parse("2026-11-15T10:00:00Z");
            ProfilePatch clearPatch = ProfilePatches.builder()
                    .clearPhone()
                    .clearPreferredVehicleType()
                    .clearHomeZoneId()
                    .build();

            var secondTransition = assertInstanceOf(
                    TransitionResult.Transitioned.class, afterSet.applyPatch(clearPatch, t2));
            Profile.Active afterClear = (Profile.Active) secondTransition.value();

            assertEquals(new FullName("Laura S."), afterClear.fullName());
            assertEquals(Optional.empty(), afterClear.phone());
            assertEquals(Optional.empty(), afterClear.preferredVehicleType());
            assertEquals(Optional.empty(), afterClear.homeZoneId());
            assertFalse(afterClear.notificationsEnabled());
            assertEquals(3L, afterClear.version());
            assertEquals(t2, afterClear.updatedAt());
        }

        @Test
        @DisplayName("PatchField.NonNull impide representar Clear en compilación para campos no anulables")
        void patchFieldNonNullExcludesClearFromNonNullableFields() {
            assertFalse(PatchField.NonNull.class.isAssignableFrom(PatchField.Clear.class));
            assertTrue(PatchField.NonNull.class.isAssignableFrom(PatchField.Unchanged.class));
            assertTrue(PatchField.NonNull.class.isAssignableFrom(PatchField.Set.class));
        }

        @Test
        @DisplayName("Active y Deleted hacen cumplir las invariantes de versión y marcas temporales")
        void enforcesVersionAndTimestampInvariants() {
            Instant beforeT0 = T0.minusSeconds(1);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Profile.Active(
                            USER_ID, EMAIL, FULL_NAME,
                            Optional.empty(), Optional.empty(), Optional.empty(),
                            true, 0L, T0, T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Profile.Active(
                            USER_ID, EMAIL, FULL_NAME,
                            Optional.empty(), Optional.empty(), Optional.empty(),
                            true, 1L, T0, beforeT0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Profile.Deleted(USER_ID, 0L, T0, T0, T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Profile.Deleted(USER_ID, 1L, T0, beforeT0, T0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new Profile.Deleted(USER_ID, 1L, T0, T0, beforeT0));
        }
    }
}
