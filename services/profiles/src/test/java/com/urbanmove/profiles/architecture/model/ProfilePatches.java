package com.urbanmove.profiles.architecture.model;

import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PatchField;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.ProfilePatch;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;

/** Utilidad de test para construir instancias de ProfilePatch sin añadir withers a producción (ADR-008 D10). */
public final class ProfilePatches {

    private ProfilePatches() {
    }

    public static ProfilePatch empty() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Constructor fluido exclusivo de tests para ProfilePatch. */
    public static final class Builder {

        private PatchField.NonNull<FullName> fullName = PatchField.unchanged();
        private PatchField<PhoneNumber> phone = PatchField.unchanged();
        private PatchField<VehicleType> preferredVehicleType = PatchField.unchanged();
        private PatchField<ZoneId> homeZoneId = PatchField.unchanged();
        private PatchField.NonNull<Boolean> notificationsEnabled = PatchField.unchanged();

        public Builder fullName(FullName value) {
            this.fullName = PatchField.set(value);
            return this;
        }

        public Builder phone(PhoneNumber value) {
            this.phone = PatchField.set(value);
            return this;
        }

        public Builder clearPhone() {
            this.phone = PatchField.clear();
            return this;
        }

        public Builder preferredVehicleType(VehicleType value) {
            this.preferredVehicleType = PatchField.set(value);
            return this;
        }

        public Builder clearPreferredVehicleType() {
            this.preferredVehicleType = PatchField.clear();
            return this;
        }

        public Builder homeZoneId(ZoneId value) {
            this.homeZoneId = PatchField.set(value);
            return this;
        }

        public Builder clearHomeZoneId() {
            this.homeZoneId = PatchField.clear();
            return this;
        }

        public Builder notificationsEnabled(boolean value) {
            this.notificationsEnabled = PatchField.set(value);
            return this;
        }

        public ProfilePatch build() {
            return new ProfilePatch(
                    fullName, phone, preferredVehicleType, homeZoneId, notificationsEnabled);
        }
    }
}
