package com.urbanmove.analytics.architecture;

import com.urbanmove.analytics.architecture.model.ParseResult;
import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.RoleSet;
import com.urbanmove.analytics.architecture.model.access.ServiceId;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserSortField;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ModelValidationTest {

    @Test
    void zoneIdAndZoneRefNullObjectBehaveAsExpected() {
        assertInstanceOf(ParseResult.Valid.class, ZoneId.parse("zone-centro"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("Zone_Centro"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(null));

        ZoneId centro = new ZoneId("zone-centro");
        assertTrue(centro.isPresent());
        assertEquals("zone-centro", centro.asNullableValue());

        assertFalse(ZoneRef.NONE.isPresent());
        assertNull(ZoneRef.NONE.asNullableValue());
        assertEquals(new ParseResult.Valid<>(ZoneRef.NONE), ZoneRef.parseNullable(null));
        assertEquals(new ParseResult.Valid<>(centro), ZoneRef.parseNullable("zone-centro"));
    }

    @Test
    void userIdAndServiceIdValidatePatterns() {
        assertInstanceOf(ParseResult.Valid.class, UserId.parse("usr-123"));
        assertInstanceOf(ParseResult.Invalid.class, UserId.parse("admin-1"));
        assertThrows(IllegalArgumentException.class, () -> new UserId("bad"));

        assertInstanceOf(ParseResult.Valid.class, ServiceId.parse("svc-analytics"));
        assertInstanceOf(ParseResult.Invalid.class, ServiceId.parse("usr-123"));
        assertThrows(IllegalArgumentException.class, () -> new ServiceId("bad"));
    }

    @Test
    void periodIdTimeSlotAndInstantRangeEnforceInvariants() {
        assertInstanceOf(ParseResult.Valid.class, PeriodId.parse("2026-11-09"));
        assertInstanceOf(ParseResult.Valid.class, PeriodId.parse("ALL"));
        assertInstanceOf(ParseResult.Invalid.class, PeriodId.parse("ab"));
        assertThrows(IllegalArgumentException.class, () -> new PeriodId("  "));

        assertInstanceOf(ParseResult.Valid.class, TimeSlotLabel.parse("06-10"));
        assertInstanceOf(ParseResult.Valid.class, TimeSlotLabel.parse("06:00-07:00"));
        assertInstanceOf(ParseResult.Invalid.class, TimeSlotLabel.parse("6-10"));

        Instant start = Instant.parse("2026-11-09T10:00:00Z");
        Instant end = Instant.parse("2026-11-09T12:00:00Z");
        InstantRange validRange = new InstantRange(start, end);
        assertEquals(start, validRange.start());
        assertThrows(IllegalArgumentException.class, () -> new InstantRange(end, start));
    }

    @Test
    void userSortFieldRoleSetAndEmptySummaryWork() {
        assertEquals(new ParseResult.Valid<>(UserSortField.RIDES_COUNT), UserSortField.parse("ridesCount"));
        assertEquals(new ParseResult.Valid<>(UserSortField.TOTAL_SPEND_EUR), UserSortField.parse("totalSpendEur"));
        assertInstanceOf(ParseResult.Invalid.class, UserSortField.parse("email"));

        assertInstanceOf(RoleSet.ParseRolesResult.Valid.class, RoleSet.parse(List.of("maintenance", "admin")));
        assertInstanceOf(RoleSet.ParseRolesResult.Invalid.class, RoleSet.parse(List.of("admin", "admin")));
        assertInstanceOf(RoleSet.ParseRolesResult.Invalid.class, RoleSet.parse(List.of()));

        RoleSet roles = RoleSet.of(Role.MAINTENANCE, Role.ADMIN);
        assertTrue(roles.contains(Role.MAINTENANCE));
        assertFalse(roles.contains(Role.USER));

        Instant now = Instant.parse("2026-11-09T10:00:00Z");
        AnalyticsSummary empty = AnalyticsSummary.empty(PeriodType.DAY, new PeriodId("2026-11-09"), now);
        assertEquals(0, empty.fleet().totalVehicles());
        assertEquals(0, empty.demand().activeHotspotsCount());
        assertEquals(now, empty.generatedAt());
    }
}
