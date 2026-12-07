package com.urbanmove.profiles.architecture.model.profile;

import com.urbanmove.profiles.architecture.model.TransitionResult;

import java.time.Instant;
import java.util.Optional;

/** Agregado Profile como jerarquía sellada de sus estados legales (Active y Deleted). */
public sealed interface Profile permits Profile.Active, Profile.Deleted {

    /** Acciones de transición sobre el ciclo de vida del perfil. */
    enum Action {
        UPDATE_PROFILE,
        DELETE_PROFILE
    }

    UserId userId();

    long version();

    Instant createdAt();

    Instant updatedAt();

    TransitionResult<Active, Action> applyPatch(ProfilePatch patch, Instant now);

    TransitionResult<Deleted, Action> delete(Instant now);

    /** Crea el perfil inicial activo al proyectar un evento UserRegistered. */
    static Active fromRegistration(UserId userId, EmailAddress email, FullName fullName, Instant now) {
        return new Active(
                userId,
                email,
                fullName,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                true,
                1L,
                now,
                now);
    }

    /** Crea una lápida en estado DELETED cuando la baja llega antes que UserRegistered. */
    static Deleted tombstone(UserId userId, Instant now) {
        return new Deleted(userId, 1L, now, now, now);
    }

    /** Perfil activo con sus datos personales y preferencias. */
    record Active(
            UserId userId,
            EmailAddress email,
            FullName fullName,
            Optional<PhoneNumber> phone,
            Optional<VehicleType> preferredVehicleType,
            Optional<ZoneId> homeZoneId,
            boolean notificationsEnabled,
            long version,
            Instant createdAt,
            Instant updatedAt) implements Profile {

        public Active {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (updatedAt.isBefore(createdAt)) {
                throw new IllegalArgumentException("updatedAt cannot be before createdAt");
            }
        }

        @Override
        public TransitionResult<Active, Action> applyPatch(ProfilePatch patch, Instant now) {
            FullName nextFullName = switch (patch.fullName()) {
                case PatchField.Unchanged<FullName> ignored -> fullName;
                case PatchField.Set<FullName> set -> set.value();
            };
            Optional<PhoneNumber> nextPhone = applyOptional(phone, patch.phone());
            Optional<VehicleType> nextPreferredVehicleType =
                    applyOptional(preferredVehicleType, patch.preferredVehicleType());
            Optional<ZoneId> nextHomeZoneId = applyOptional(homeZoneId, patch.homeZoneId());
            boolean nextNotificationsEnabled = switch (patch.notificationsEnabled()) {
                case PatchField.Unchanged<Boolean> ignored -> notificationsEnabled;
                case PatchField.Set<Boolean> set -> set.value();
            };
            Active updated = new Active(
                    userId,
                    email,
                    nextFullName,
                    nextPhone,
                    nextPreferredVehicleType,
                    nextHomeZoneId,
                    nextNotificationsEnabled,
                    version + 1L,
                    createdAt,
                    now);
            return new TransitionResult.Transitioned<>(updated);
        }

        @Override
        public TransitionResult<Deleted, Action> delete(Instant now) {
            return new TransitionResult.Transitioned<>(
                    new Deleted(userId, version + 1L, createdAt, now, now));
        }

        private static <T> Optional<T> applyOptional(Optional<T> current, PatchField<T> field) {
            return switch (field) {
                case PatchField.Unchanged<T> ignored -> current;
                case PatchField.Clear<T> ignored -> Optional.empty();
                case PatchField.Set<T> set -> Optional.of(set.value());
            };
        }
    }

    /** Perfil dado de baja lógica sin campos de datos personales (PII). */
    record Deleted(
            UserId userId,
            long version,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) implements Profile {

        public Deleted {
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            if (updatedAt.isBefore(createdAt)) {
                throw new IllegalArgumentException("updatedAt cannot be before createdAt");
            }
            if (deletedAt.isBefore(createdAt)) {
                throw new IllegalArgumentException("deletedAt cannot be before createdAt");
            }
        }

        @Override
        public TransitionResult<Active, Action> applyPatch(ProfilePatch patch, Instant now) {
            return new TransitionResult.Rejected<>(
                    Action.UPDATE_PROFILE, "Cannot update a profile in state DELETED.");
        }

        @Override
        public TransitionResult<Deleted, Action> delete(Instant now) {
            return new TransitionResult.Rejected<>(
                    Action.DELETE_PROFILE, "Profile is already DELETED.");
        }
    }
}
