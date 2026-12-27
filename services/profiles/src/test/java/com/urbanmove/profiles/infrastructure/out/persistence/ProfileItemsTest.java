package com.urbanmove.profiles.infrastructure.out.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.urbanmove.profiles.architecture.model.profile.EmailAddress;
import com.urbanmove.profiles.architecture.model.profile.FullName;
import com.urbanmove.profiles.architecture.model.profile.PhoneNumber;
import com.urbanmove.profiles.architecture.model.profile.Profile;
import com.urbanmove.profiles.architecture.model.profile.UserId;
import com.urbanmove.profiles.architecture.model.profile.VehicleType;
import com.urbanmove.profiles.architecture.model.profile.ZoneId;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Tests unitarios de ProfileItems: ida y vuelta de Active/Deleted, formato UTC con milisegundos y cero PII en Deleted. */
final class ProfileItemsTest {

    @Test
    void roundTripsActiveProfileWithAllFieldsAndFixedMillisecondUtcTimestamps() {
        Instant created = Instant.parse("2026-11-15T08:55:01Z");
        Instant updated = Instant.parse("2026-11-15T09:10:00Z");
        Profile.Active active = new Profile.Active(
                new UserId("usr-0007"),
                new EmailAddress("laura@example.com"),
                new FullName("Laura Santana"),
                Optional.of(new PhoneNumber("+34 612 345 678")),
                Optional.of(VehicleType.SCOOTER),
                Optional.of(new ZoneId("tafira")),
                false,
                2L,
                created,
                updated);

        Map<String, AttributeValue> item = ProfileItems.toItem(active);
        assertEquals("2026-11-15T08:55:01.000Z", item.get("createdAt").s());
        assertEquals("2026-11-15T09:10:00.000Z", item.get("updatedAt").s());
        Profile restored = ProfileItems.fromItem(item);

        assertEquals(active, restored);
    }

    @Test
    void deletedProfilePersistsZeroPiiAttributesAndFormatsTimestampsWithMillis() {
        Instant created = Instant.parse("2026-11-15T08:55:01Z");
        Instant deletedAt = Instant.parse("2026-11-20T18:45:00Z");
        Profile.Deleted deleted = new Profile.Deleted(
                new UserId("usr-0007"), 3L, created, deletedAt, deletedAt);

        Map<String, AttributeValue> item = ProfileItems.toItem(deleted);

        assertEquals(
                Set.of("pk", "userId", "status", "version", "createdAt", "updatedAt", "deletedAt"),
                item.keySet());
        assertEquals("2026-11-20T18:45:00.000Z", item.get("deletedAt").s());
        assertFalse(item.containsKey("email"));
        assertFalse(item.containsKey("fullName"));
        assertFalse(item.containsKey("phone"));
        assertFalse(item.containsKey("preferredVehicleType"));
        assertFalse(item.containsKey("homeZoneId"));
        assertFalse(item.containsKey("notificationsEnabled"));
        assertEquals(deleted, ProfileItems.fromItem(item));

        Map<String, AttributeValue> processed = ProfileItems.processedEventItem(UUID.randomUUID(), created);
        assertEquals("2026-11-15T08:55:01.000Z", processed.get("processedAt").s());
    }
}
