package com.urbanmove.profiles.infrastructure.in.http;

import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** Representación JSON de un perfil conforme a profiles.yaml#/components/schemas/Profile. */
public record ProfileResponse(
        String userId,
        String email,
        String fullName,
        String phone,
        String preferredVehicleType,
        String homeZoneId,
        boolean notificationsEnabled,
        String status,
        long version,
        String createdAt,
        String updatedAt,
        String deletedAt) {

    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    public static ProfileResponse from(Profile profile) {
        return switch (profile) {
            case Profile.Active active -> new ProfileResponse(
                    active.userId().value(),
                    active.email().value(),
                    active.fullName().value(),
                    active.phone().map(PhoneNumber::value).orElse(null),
                    active.preferredVehicleType().map(VehicleType::name).orElse(null),
                    active.homeZoneId().map(ZoneId::value).orElse(null),
                    active.notificationsEnabled(),
                    statusOf(active),
                    active.version(),
                    format(active.createdAt()),
                    format(active.updatedAt()),
                    null);
            case Profile.Deleted deleted -> new ProfileResponse(
                    deleted.userId().value(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    statusOf(deleted),
                    deleted.version(),
                    format(deleted.createdAt()),
                    format(deleted.updatedAt()),
                    format(deleted.deletedAt()));
        };
    }

    public static String statusOf(Profile profile) {
        return switch (profile) {
            case Profile.Active ignored -> "ACTIVE";
            case Profile.Deleted ignored -> "DELETED";
        };
    }

    private static String format(Instant instant) {
        return TIMESTAMP_FORMATTER.format(instant);
    }
}
