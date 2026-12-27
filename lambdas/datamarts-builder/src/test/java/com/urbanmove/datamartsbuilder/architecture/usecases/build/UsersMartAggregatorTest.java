package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart.UserMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class UsersMartAggregatorTest {

    private static final Instant GENERATED = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    void reconcilesRolesAndTracksActiveFlagAndAccumulatedMetrics() {
        Map<UserId, UserRoleState> roles = new HashMap<>();
        roles.put(new UserId("usr-pre"), new UserRoleState(
                new UserId("usr-pre"), UserRole.MAINTENANCE, Instant.parse("2026-11-08T10:00:00Z")));

        List<TrustedEvent> events = EventOrdering.sort(List.of(
                // usr-inactive: registered only -> isActive=false, lastActivityAt=null
                TestEvents.userRegistered("e1", "2026-11-09T07:00:00Z", "usr-inactive", "user"),
                // usr-cancel: only cancellation -> isActive=false, lastActivityAt!=null, defaults to USER
                TestEvents.reservationCancelled("e2", "2026-11-09T08:00:00Z", "res-x", "veh-1", "BIKE", "usr-cancel", "zone-a"),
                // usr-admin: activity BEFORE UserRegistered -> role reconciled to ADMIN
                TestEvents.vehicleReserved("e3", "2026-11-09T08:05:00Z", "res-1", "veh-1", "BIKE", "usr-admin", "zone-a"),
                TestEvents.rideStarted("e4", "2026-11-09T08:07:00Z", "ride-1", "veh-1", "BIKE", "usr-admin", "res-1", "zone-a", "2026-11-09T08:07:00Z"),
                TestEvents.rideFinished("e5", "2026-11-09T08:17:00Z", "ride-1", "veh-1", "BIKE", "usr-admin",
                        "zone-a", "zone-b", "2026-11-09T08:07:00Z", "2026-11-09T08:17:00Z", 600, 2.5, 3.25),
                TestEvents.rideFinished("e6", "2026-11-09T09:10:00Z", "ride-2", "veh-1", "BIKE", "usr-admin",
                        "zone-b", "zone-a", "2026-11-09T09:00:00Z", "2026-11-09T09:10:00Z", 600, null, 1.75),
                TestEvents.userRegistered("e7", "2026-11-09T10:00:00Z", "usr-admin", "admin"),
                // usr-pre: RideStarted only -> isActive=true, inherits MAINTENANCE role from pre-seeded state
                TestEvents.rideStarted("e8", "2026-11-09T11:00:00Z", "ride-3", "veh-2", "SCOOTER", "usr-pre", null, "zone-a", "2026-11-09T11:00:00Z")));

        List<UsersMart> marts = new UsersMartAggregator().aggregate(events, roles, GENERATED);
        assertEquals(4, marts.size());

        UsersMart dayMart = marts.stream()
                .filter(m -> m.periodKey().equals(new PeriodKey(PeriodType.DAY, "2026-11-09")))
                .findFirst()
                .orElseThrow();

        assertEquals(2, dayMart.summary().registeredUsersCount());
        assertEquals(2, dayMart.summary().activeUsersCount());
        assertEquals(2, dayMart.summary().totalRidesCount());
        assertEquals(1, dayMart.summary().totalCancellationsCount());
        assertEquals(0, dayMart.summary().totalExpirationsCount());

        UserMetrics inactive = user(dayMart, "usr-inactive");
        assertFalse(inactive.isActive());
        assertNull(inactive.lastActivityAt());
        assertEquals(UserRole.USER, inactive.role());

        UserMetrics cancelOnly = user(dayMart, "usr-cancel");
        assertFalse(cancelOnly.isActive());
        assertEquals(1, cancelOnly.cancellationsCount());
        assertEquals(Instant.parse("2026-11-09T08:00:00Z"), cancelOnly.lastActivityAt());
        assertEquals(UserRole.USER, cancelOnly.role());

        UserMetrics admin = user(dayMart, "usr-admin");
        assertTrue(admin.isActive());
        assertEquals(UserRole.ADMIN, admin.role());
        assertEquals(1, admin.reservationsCount());
        assertEquals(2, admin.ridesCount());
        assertEquals(1200L, admin.totalDurationSeconds());
        assertEquals(2.5, admin.totalDistanceKm());
        assertEquals(5.0, admin.totalSpendEur());
        assertEquals(Instant.parse("2026-11-09T09:10:00Z"), admin.lastActivityAt());

        UserMetrics pre = user(dayMart, "usr-pre");
        assertTrue(pre.isActive());
        assertEquals(UserRole.MAINTENANCE, pre.role());
    }

    private static UserMetrics user(UsersMart mart, String userId) {
        return mart.items().stream()
                .filter(u -> u.userId().equals(new UserId(userId)))
                .findFirst()
                .orElseThrow();
    }
}
