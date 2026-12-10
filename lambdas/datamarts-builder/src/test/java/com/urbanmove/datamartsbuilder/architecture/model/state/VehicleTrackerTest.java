package com.urbanmove.datamartsbuilder.architecture.model.state;

import com.urbanmove.datamartsbuilder.architecture.model.TransitionResult;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class VehicleTrackerTest {

    private static final VehicleId VEH = new VehicleId("veh-001");
    private static final ZoneId ZONE_A = new ZoneId("zone-a");
    private static final ZoneId ZONE_B = new ZoneId("zone-b");
    private static final Instant T0 = Instant.parse("2026-11-09T08:00:00Z");

    @Test
    void supportsFullHappyPathLifecycleAndDirectRideFromAvailable() {
        VehicleTracker initial = VehicleTracker.purchased(VEH, VehicleType.BIKE, ZONE_A, T0);
        assertEquals(VehicleState.AVAILABLE, initial.state());
        assertEquals(ZONE_A, initial.lastKnownZone());
        assertFalse(initial.batteryLowPending());
        assertNull(initial.withdrawnAt());

        VehicleTracker reserved = assertTransitioned(initial.reserve(T0.plusSeconds(10)));
        assertEquals(VehicleState.RESERVED, reserved.state());

        VehicleTracker inUse = assertTransitioned(reserved.startRide(T0.plusSeconds(20)));
        assertEquals(VehicleState.IN_USE, inUse.state());

        VehicleTracker returned = assertTransitioned(inUse.finishRide(ZONE_B, T0.plusSeconds(300)));
        assertEquals(VehicleState.AVAILABLE, returned.state());
        assertEquals(ZONE_B, returned.lastKnownZone());

        VehicleTracker directRide = assertTransitioned(returned.startRide(T0.plusSeconds(400)));
        assertEquals(VehicleState.IN_USE, directRide.state());

        VehicleTracker finishedDirect = assertTransitioned(directRide.finishRide(ZONE_A, T0.plusSeconds(700)));
        assertEquals(VehicleState.AVAILABLE, finishedDirect.state());
        assertEquals(ZONE_A, finishedDirect.lastKnownZone());
    }

    @Test
    void handlesDeferredLowBatteryAcrossReservedCancelledExpiredAndInUseStates() {
        VehicleTracker available = VehicleTracker.purchased(VEH, VehicleType.SCOOTER, ZONE_A, T0);

        VehicleTracker immediateLow = assertTransitioned(available.reportLowBattery(T0.plusSeconds(5)));
        assertEquals(VehicleState.LOW_BATTERY, immediateLow.state());
        assertFalse(immediateLow.batteryLowPending());

        VehicleTracker reserved = assertTransitioned(available.reserve(T0.plusSeconds(10)));
        VehicleTracker reservedLow = assertTransitioned(reserved.reportLowBattery(T0.plusSeconds(15)));
        assertEquals(VehicleState.RESERVED, reservedLow.state());
        assertTrue(reservedLow.batteryLowPending());

        VehicleTracker afterCancel = assertTransitioned(reservedLow.cancelReservation(T0.plusSeconds(20)));
        assertEquals(VehicleState.LOW_BATTERY, afterCancel.state());
        assertFalse(afterCancel.batteryLowPending());

        VehicleTracker afterExpire = assertTransitioned(reservedLow.expireReservation(T0.plusSeconds(20)));
        assertEquals(VehicleState.LOW_BATTERY, afterExpire.state());
        assertFalse(afterExpire.batteryLowPending());

        VehicleTracker startedWithPending = assertTransitioned(reservedLow.startRide(T0.plusSeconds(25)));
        assertEquals(VehicleState.IN_USE, startedWithPending.state());
        assertTrue(startedWithPending.batteryLowPending());

        VehicleTracker finishedToLow = assertTransitioned(startedWithPending.finishRide(ZONE_B, T0.plusSeconds(300)));
        assertEquals(VehicleState.LOW_BATTERY, finishedToLow.state());
        assertEquals(ZONE_B, finishedToLow.lastKnownZone());
        assertFalse(finishedToLow.batteryLowPending());

        VehicleTracker inUse = assertTransitioned(available.startRide(T0.plusSeconds(400)));
        VehicleTracker inUseLow = assertTransitioned(inUse.reportLowBattery(T0.plusSeconds(420)));
        assertEquals(VehicleState.IN_USE, inUseLow.state());
        assertTrue(inUseLow.batteryLowPending());
        VehicleTracker finishedInUseLow = assertTransitioned(inUseLow.finishRide(ZONE_B, T0.plusSeconds(500)));
        assertEquals(VehicleState.LOW_BATTERY, finishedInUseLow.state());
        assertFalse(finishedInUseLow.batteryLowPending());
    }

    @Test
    void supportsMaintenanceRelocationAndRetirementAcrossWorkshopStates() {
        VehicleTracker available = VehicleTracker.purchased(VEH, VehicleType.BIKE, ZONE_A, T0);
        VehicleTracker relocatedFromAvailable = assertTransitioned(available.relocate(ZONE_B, T0.plusSeconds(10)));
        assertEquals(ZONE_B, relocatedFromAvailable.lastKnownZone());
        assertEquals(VehicleState.AVAILABLE, relocatedFromAvailable.state());

        VehicleTracker lowBattery = assertTransitioned(relocatedFromAvailable.reportLowBattery(T0.plusSeconds(20)));
        VehicleTracker relocatedFromLow = assertTransitioned(lowBattery.relocate(ZONE_A, T0.plusSeconds(30)));
        assertEquals(ZONE_A, relocatedFromLow.lastKnownZone());
        assertEquals(VehicleState.LOW_BATTERY, relocatedFromLow.state());

        VehicleTracker withdrawnFromAvailable = assertTransitioned(
                available.withdrawForMaintenance(ZONE_A, T0.plusSeconds(40)));
        assertEquals(VehicleState.WITHDRAWN, withdrawnFromAvailable.state());
        assertEquals(T0.plusSeconds(40), withdrawnFromAvailable.withdrawnAt());

        VehicleTracker withdrawnFromLow = assertTransitioned(
                lowBattery.withdrawForMaintenance(ZONE_B, T0.plusSeconds(50)));
        assertEquals(VehicleState.WITHDRAWN, withdrawnFromLow.state());

        for (VehicleState workshopState : List.of(
                VehicleState.WITHDRAWN,
                VehicleState.CHARGING,
                VehicleState.REPAIRING,
                VehicleState.READY_FOR_SERVICE)) {
            VehicleTracker tracker = new VehicleTracker(
                    VEH, VehicleType.BIKE, workshopState, ZONE_A, false, T0, T0);

            VehicleTracker returned = assertTransitioned(tracker.returnToService(ZONE_B, T0.plusSeconds(60)));
            assertEquals(VehicleState.AVAILABLE, returned.state());
            assertEquals(ZONE_B, returned.lastKnownZone());
            assertNull(returned.withdrawnAt());

            VehicleTracker retired = assertTransitioned(tracker.retire(T0.plusSeconds(70)));
            assertEquals(VehicleState.RETIRED, retired.state());
            assertEquals(ZONE_A, retired.lastKnownZone());
            assertNull(retired.withdrawnAt());
        }
    }

    @Test
    void rejectsIllegalTransitionsWithExplicitAction() {
        VehicleTracker available = VehicleTracker.purchased(VEH, VehicleType.BIKE, ZONE_A, T0);
        VehicleTracker reserved = assertTransitioned(available.reserve(T0.plusSeconds(10)));
        VehicleTracker inUse = assertTransitioned(reserved.startRide(T0.plusSeconds(20)));
        VehicleTracker lowBattery = assertTransitioned(available.reportLowBattery(T0.plusSeconds(30)));
        VehicleTracker withdrawn = assertTransitioned(lowBattery.withdrawForMaintenance(ZONE_A, T0.plusSeconds(40)));
        VehicleTracker retired = assertTransitioned(withdrawn.retire(T0.plusSeconds(50)));

        assertRejected(VehicleTracker.Action.RESERVE, lowBattery.reserve(T0));
        assertRejected(VehicleTracker.Action.RESERVE, withdrawn.reserve(T0));
        assertRejected(VehicleTracker.Action.RESERVE, retired.reserve(T0));

        assertRejected(VehicleTracker.Action.CANCEL_RESERVATION, available.cancelReservation(T0));
        assertRejected(VehicleTracker.Action.EXPIRE_RESERVATION, available.expireReservation(T0));
        assertRejected(VehicleTracker.Action.START_RIDE, lowBattery.startRide(T0));
        assertRejected(VehicleTracker.Action.FINISH_RIDE, available.finishRide(ZONE_A, T0));

        assertRejected(VehicleTracker.Action.WITHDRAW_FOR_MAINTENANCE, reserved.withdrawForMaintenance(ZONE_A, T0));
        assertRejected(VehicleTracker.Action.WITHDRAW_FOR_MAINTENANCE, inUse.withdrawForMaintenance(ZONE_A, T0));
        assertRejected(VehicleTracker.Action.RETURN_TO_SERVICE, available.returnToService(ZONE_A, T0));

        assertRejected(VehicleTracker.Action.RELOCATE, reserved.relocate(ZONE_B, T0));
        assertRejected(VehicleTracker.Action.RELOCATE, inUse.relocate(ZONE_B, T0));
        assertRejected(VehicleTracker.Action.RELOCATE, withdrawn.relocate(ZONE_B, T0));

        assertRejected(VehicleTracker.Action.RETIRE, available.retire(T0));
        assertRejected(VehicleTracker.Action.RETIRE, inUse.retire(T0));
        assertRejected(VehicleTracker.Action.RETIRE, retired.retire(T0));
    }

    private static VehicleTracker assertTransitioned(TransitionResult<VehicleTracker, VehicleTracker.Action> result) {
        var transitioned = assertInstanceOf(TransitionResult.Transitioned.class, result);
        return (VehicleTracker) transitioned.value();
    }

    private static void assertRejected(
            VehicleTracker.Action expectedAction,
            TransitionResult<VehicleTracker, VehicleTracker.Action> result) {
        var rejected = assertInstanceOf(TransitionResult.Rejected.class, result);
        assertEquals(expectedAction, rejected.action());
    }
}
