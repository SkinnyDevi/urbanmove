package com.urbanmove.profiles.architecture.model.profile;

/** Parche parcial de datos personales y preferencias modificables del perfil. */
public record ProfilePatch(
        PatchField.NonNull<FullName> fullName,
        PatchField<PhoneNumber> phone,
        PatchField<VehicleType> preferredVehicleType,
        PatchField<ZoneId> homeZoneId,
        PatchField.NonNull<Boolean> notificationsEnabled) {
}
