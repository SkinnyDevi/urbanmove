package com.urbanmove.profiles.infrastructure.out.persistence;

import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.EXPIRES_AT;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.PK;
import static com.urbanmove.profiles.infrastructure.out.persistence.ProfilesTable.PROCESSED_EVENTS_TTL;

import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Traducción bidireccional entre el agregado Profile y los ítems DynamoDB (sin PII en estado DELETED). */
final class ProfileItems {

    static final String STATUS_ACTIVE = "ACTIVE";
    static final String STATUS_DELETED = "DELETED";

    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private static final String ATTR_USER_ID = "userId";
    private static final String ATTR_STATUS = "status";
    private static final String ATTR_EMAIL = "email";
    private static final String ATTR_FULL_NAME = "fullName";
    private static final String ATTR_PHONE = "phone";
    private static final String ATTR_PREFERRED_VEHICLE_TYPE = "preferredVehicleType";
    private static final String ATTR_HOME_ZONE_ID = "homeZoneId";
    private static final String ATTR_NOTIFICATIONS_ENABLED = "notificationsEnabled";
    private static final String ATTR_VERSION = "version";
    private static final String ATTR_CREATED_AT = "createdAt";
    private static final String ATTR_UPDATED_AT = "updatedAt";
    private static final String ATTR_DELETED_AT = "deletedAt";
    private static final String ATTR_EVENT_ID = "eventId";
    private static final String ATTR_PROCESSED_AT = "processedAt";

    private ProfileItems() {
    }

    static Map<String, AttributeValue> toItem(Profile.Active profile) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(ProfilesTable.profileKey(profile.userId())));
        item.put(ATTR_USER_ID, s(profile.userId().value()));
        item.put(ATTR_STATUS, s(STATUS_ACTIVE));
        item.put(ATTR_EMAIL, s(profile.email().value()));
        item.put(ATTR_FULL_NAME, s(profile.fullName().value()));
        profile.phone().ifPresent(phone -> item.put(ATTR_PHONE, s(phone.value())));
        profile.preferredVehicleType()
                .ifPresent(type -> item.put(ATTR_PREFERRED_VEHICLE_TYPE, s(type.name())));
        profile.homeZoneId().ifPresent(zone -> item.put(ATTR_HOME_ZONE_ID, s(zone.value())));
        item.put(ATTR_NOTIFICATIONS_ENABLED, AttributeValue.fromBool(profile.notificationsEnabled()));
        item.put(ATTR_VERSION, n(profile.version()));
        item.put(ATTR_CREATED_AT, s(timestamp(profile.createdAt())));
        item.put(ATTR_UPDATED_AT, s(timestamp(profile.updatedAt())));
        return item;
    }

    static Map<String, AttributeValue> toItem(Profile.Deleted profile) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(ProfilesTable.profileKey(profile.userId())));
        item.put(ATTR_USER_ID, s(profile.userId().value()));
        item.put(ATTR_STATUS, s(STATUS_DELETED));
        item.put(ATTR_VERSION, n(profile.version()));
        item.put(ATTR_CREATED_AT, s(timestamp(profile.createdAt())));
        item.put(ATTR_UPDATED_AT, s(timestamp(profile.updatedAt())));
        item.put(ATTR_DELETED_AT, s(timestamp(profile.deletedAt())));
        return item;
    }

    static Map<String, AttributeValue> processedEventItem(UUID eventId, Instant processedAt) {
        long expiresAt = processedAt.plus(PROCESSED_EVENTS_TTL).getEpochSecond();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(ProfilesTable.processedKey(eventId)));
        item.put(ATTR_EVENT_ID, s(eventId.toString()));
        item.put(ATTR_PROCESSED_AT, s(timestamp(processedAt)));
        item.put(EXPIRES_AT, n(expiresAt));
        return item;
    }

    static Profile fromItem(Map<String, AttributeValue> item) {
        Objects.requireNonNull(item, "item");
        String status = requireString(item, ATTR_STATUS);
        UserId userId = new UserId(requireString(item, ATTR_USER_ID));
        long version = requireLong(item, ATTR_VERSION);
        Instant createdAt = Instant.parse(requireString(item, ATTR_CREATED_AT));
        Instant updatedAt = Instant.parse(requireString(item, ATTR_UPDATED_AT));
        return switch (status) {
            case STATUS_ACTIVE -> new Profile.Active(
                    userId,
                    new EmailAddress(requireString(item, ATTR_EMAIL)),
                    new FullName(requireString(item, ATTR_FULL_NAME)),
                    optionalString(item, ATTR_PHONE).map(PhoneNumber::new),
                    optionalString(item, ATTR_PREFERRED_VEHICLE_TYPE).map(VehicleType::fromValue),
                    optionalString(item, ATTR_HOME_ZONE_ID).map(ZoneId::new),
                    requireBoolean(item, ATTR_NOTIFICATIONS_ENABLED),
                    version,
                    createdAt,
                    updatedAt);
            case STATUS_DELETED -> new Profile.Deleted(
                    userId,
                    version,
                    createdAt,
                    updatedAt,
                    Instant.parse(requireString(item, ATTR_DELETED_AT)));
            default -> throw new IllegalStateException("Unsupported persisted profile status: " + status);
        };
    }

    static String timestamp(Instant instant) {
        return TIMESTAMP_FORMATTER.format(instant);
    }

    static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    static AttributeValue n(long value) {
        return AttributeValue.fromN(Long.toString(value));
    }

    private static String requireString(Map<String, AttributeValue> item, String attribute) {
        AttributeValue value = item.get(attribute);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Missing string attribute '" + attribute + "' in profile item");
        }
        return value.s();
    }

    private static Optional<String> optionalString(Map<String, AttributeValue> item, String attribute) {
        AttributeValue value = item.get(attribute);
        if (value == null || Boolean.TRUE.equals(value.nul()) || value.s() == null) {
            return Optional.empty();
        }
        return Optional.of(value.s());
    }

    private static long requireLong(Map<String, AttributeValue> item, String attribute) {
        AttributeValue value = item.get(attribute);
        if (value == null || value.n() == null) {
            throw new IllegalStateException("Missing numeric attribute '" + attribute + "' in profile item");
        }
        return Long.parseLong(value.n());
    }

    private static boolean requireBoolean(Map<String, AttributeValue> item, String attribute) {
        AttributeValue value = item.get(attribute);
        if (value == null || value.bool() == null) {
            throw new IllegalStateException("Missing boolean attribute '" + attribute + "' in profile item");
        }
        return value.bool();
    }
}
