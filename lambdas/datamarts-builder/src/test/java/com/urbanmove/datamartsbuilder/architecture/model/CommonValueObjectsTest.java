package com.urbanmove.datamartsbuilder.architecture.model;

import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceReason;
import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceWork;
import com.urbanmove.datamartsbuilder.architecture.model.common.MoneyEur;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.TimeSlot;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CommonValueObjectsTest {

    @Test
    void zoneIdAndZoneRefEnforcePatternAndNullObjectSemantics() {
        var valid = ZoneId.parse("zone-centro");
        assertInstanceOf(ParseResult.Valid.class, valid);
        ZoneId zoneId = ((ParseResult.Valid<ZoneId>) valid).value();
        assertTrue(zoneId.isPresent());
        assertEquals("zone-centro", zoneId.asNullableValue());

        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse("Zone_Centro"));
        assertInstanceOf(ParseResult.Invalid.class, ZoneId.parse(null));

        assertFalse(ZoneRef.NONE.isPresent());
        assertNull(ZoneRef.NONE.asNullableValue());
    }

    @Test
    void vehicleAndUserIdentifiersValidateStrictPrefixes() {
        assertInstanceOf(ParseResult.Valid.class, VehicleId.parse("veh-bike-001"));
        assertInstanceOf(ParseResult.Invalid.class, VehicleId.parse("bike-001"));
        assertThrows(IllegalArgumentException.class, () -> new VehicleId("bad"));

        assertInstanceOf(ParseResult.Valid.class, UserId.parse("usr-alice-01"));
        assertInstanceOf(ParseResult.Invalid.class, UserId.parse("svc-analytics"));
        assertThrows(IllegalArgumentException.class, () -> new UserId("bad"));
    }

    @Test
    void timeSlotAndPeriodKeyComputeUtcBucketsConsistently() {
        Instant instant = Instant.parse("2026-11-09T08:35:12.000Z");
        TimeSlot slot = TimeSlot.from(instant);
        assertEquals("2026-11-09", slot.eventDate());
        assertEquals(Instant.parse("2026-11-09T08:00:00.000Z"), slot.hourStart());
        assertEquals(Instant.parse("2026-11-09T09:00:00.000Z"), slot.hourEnd());
        assertEquals("06-10", slot.timeSlotLabel());
        assertEquals("2026-W46", slot.periodWeek());
        assertEquals("2026-11", slot.periodMonth());
        assertEquals("MONDAY", slot.dayOfWeek());

        assertEquals(new PeriodKey(PeriodType.DAY, "2026-11-09"), PeriodKey.forInstant(PeriodType.DAY, instant));
        assertEquals(new PeriodKey(PeriodType.WEEK, "2026-W46"), PeriodKey.forInstant(PeriodType.WEEK, instant));
        assertEquals(new PeriodKey(PeriodType.MONTH, "2026-11"), PeriodKey.forInstant(PeriodType.MONTH, instant));
        assertEquals(PeriodKey.all(), PeriodKey.forInstant(PeriodType.ALL, instant));

        assertInstanceOf(ParseResult.Valid.class, PeriodKey.parse(PeriodType.DAY, "2026-11-09"));
        assertInstanceOf(ParseResult.Invalid.class, PeriodKey.parse(PeriodType.DAY, "2026-11"));
    }

    @Test
    void enumsAndMoneyParseAndAggregateCleanly() {
        assertEquals(VehicleType.SCOOTER, ((ParseResult.Valid<VehicleType>) VehicleType.parse("scooter")).value());
        assertEquals(UserRole.MAINTENANCE, ((ParseResult.Valid<UserRole>) UserRole.parse("maintenance")).value());
        assertEquals("maintenance", UserRole.MAINTENANCE.wireValue());
        assertEquals(
                RelocationStrategy.THRESHOLD_RULE,
                ((ParseResult.Valid<RelocationStrategy>) RelocationStrategy.parse("THRESHOLD_RULE")).value());
        assertEquals(
                MaintenanceReason.LOW_BATTERY,
                ((ParseResult.Valid<MaintenanceReason>) MaintenanceReason.parse("LOW_BATTERY")).value());
        assertEquals(
                MaintenanceWork.RECHARGE,
                ((ParseResult.Valid<MaintenanceWork>) MaintenanceWork.parse("RECHARGE")).value());

        MoneyEur sum = new MoneyEur(new BigDecimal("1.255")).add(new MoneyEur(new BigDecimal("2.00")));
        assertEquals(new BigDecimal("3.26"), sum.amount());
        assertEquals("EUR", sum.currency());
        assertInstanceOf(ParseResult.Invalid.class, MoneyEur.parse(new BigDecimal("-0.01")));
    }

    @Test
    void vehicleTrackerHandlesDeferredBatteryLowAndRetirementTransitions() {
        Instant t0 = Instant.parse("2026-11-09T08:00:00Z");
        Instant t1 = Instant.parse("2026-11-09T08:05:00Z");
        Instant t2 = Instant.parse("2026-11-09T08:10:00Z");
        Instant t3 = Instant.parse("2026-11-09T08:20:00Z");
        Instant t4 = Instant.parse("2026-11-09T08:30:00Z");
        Instant t5 = Instant.parse("2026-11-09T08:40:00Z");

        VehicleTracker initial = VehicleTracker.purchased(
                new VehicleId("veh-001"), VehicleType.BIKE, new ZoneId("zone-centro"), t0);
        assertEquals(VehicleState.AVAILABLE, initial.state());

        VehicleTracker reserved = assertTransitioned(initial.reserve(t1));
        assertEquals(VehicleState.RESERVED, reserved.state());

        VehicleTracker inUse = assertTransitioned(reserved.startRide(t2));
        assertEquals(VehicleState.IN_USE, inUse.state());

        VehicleTracker lowPending = assertTransitioned(inUse.reportLowBattery(t2.plusSeconds(30)));
        assertEquals(VehicleState.IN_USE, lowPending.state());
        assertTrue(lowPending.batteryLowPending());

        VehicleTracker finished = assertTransitioned(lowPending.finishRide(new ZoneId("zone-puerto"), t3));
        assertEquals(VehicleState.LOW_BATTERY, finished.state());
        assertEquals(new ZoneId("zone-puerto"), finished.lastKnownZone());
        assertFalse(finished.batteryLowPending());

        assertInstanceOf(TransitionResult.Rejected.class, finished.reserve(t3.plusSeconds(5)));

        VehicleTracker withdrawn = assertTransitioned(finished.withdrawForMaintenance(new ZoneId("zone-puerto"), t4));
        assertEquals(VehicleState.WITHDRAWN, withdrawn.state());

        VehicleTracker retired = assertTransitioned(withdrawn.retire(t5));
        assertEquals(VehicleState.RETIRED, retired.state());
    }

    @Test
    void datamartAndContractSchemasArePackagedOnClasspath() {
        List<String> resources = List.of(
                "datamarts/schemas/dm_demand.schema.json",
                "datamarts/schemas/dm_fleet.schema.json",
                "datamarts/schemas/dm_maintenance.schema.json",
                "datamarts/schemas/dm_operations.schema.json",
                "datamarts/schemas/dm_reservations.schema.json",
                "datamarts/schemas/dm_rides.schema.json",
                "datamarts/schemas/dm_users.schema.json",
                "datamarts/schemas/trusted-event.schema.json",
                "contracts/asyncapi/schemas/common.schema.json");
        ClassLoader cl = CommonValueObjectsTest.class.getClassLoader();
        for (String resource : resources) {
            try (InputStream is = cl.getResourceAsStream(resource)) {
                assertNotNull(is, "Missing packaged schema resource: " + resource);
            } catch (Exception e) {
                throw new AssertionError("Failed reading resource " + resource, e);
            }
        }
    }

    private static VehicleTracker assertTransitioned(TransitionResult<VehicleTracker, VehicleTracker.Action> result) {
        assertInstanceOf(TransitionResult.Transitioned.class, result);
        return ((TransitionResult.Transitioned<VehicleTracker, VehicleTracker.Action>) result).value();
    }
}
