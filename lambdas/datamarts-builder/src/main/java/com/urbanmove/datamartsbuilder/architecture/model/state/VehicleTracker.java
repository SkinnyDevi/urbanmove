package com.urbanmove.datamartsbuilder.architecture.model.state;

import com.urbanmove.datamartsbuilder.architecture.model.TransitionResult;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;

import java.time.Instant;

/** Estado proyectado de un vehículo para calcular dm_fleet, dm_demand y dm_maintenance. */
public record VehicleTracker(
        VehicleId vehicleId,
        VehicleType vehicleType,
        VehicleState state,
        ZoneRef lastKnownZone,
        boolean batteryLowPending,
        Instant withdrawnAt,
        Instant updatedAt) {

    public enum Action {
        RESERVE,
        CANCEL_RESERVATION,
        EXPIRE_RESERVATION,
        START_RIDE,
        FINISH_RIDE,
        REPORT_LOW_BATTERY,
        WITHDRAW_FOR_MAINTENANCE,
        RETURN_TO_SERVICE,
        RELOCATE,
        RETIRE
    }

    public VehicleTracker {
        if (vehicleId == null) {
            throw new IllegalArgumentException("vehicleId must not be null");
        }
        if (vehicleType == null) {
            throw new IllegalArgumentException("vehicleType must not be null");
        }
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        if (lastKnownZone == null) {
            throw new IllegalArgumentException("lastKnownZone must not be null");
        }
        if (updatedAt == null) {
            throw new IllegalArgumentException("updatedAt must not be null");
        }
    }

    public static VehicleTracker purchased(
            VehicleId vehicleId, VehicleType vehicleType, ZoneId initialZoneId, Instant purchasedAt) {
        return new VehicleTracker(
                vehicleId,
                vehicleType,
                VehicleState.AVAILABLE,
                initialZoneId,
                false,
                null,
                purchasedAt);
    }

    public TransitionResult<VehicleTracker, Action> reserve(Instant at) {
        if (state != VehicleState.AVAILABLE) {
            return rejected(Action.RESERVE, "Cannot reserve vehicle from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, VehicleState.RESERVED, lastKnownZone, batteryLowPending, withdrawnAt, at));
    }

    public TransitionResult<VehicleTracker, Action> cancelReservation(Instant at) {
        return releaseReservation(Action.CANCEL_RESERVATION, at);
    }

    public TransitionResult<VehicleTracker, Action> expireReservation(Instant at) {
        return releaseReservation(Action.EXPIRE_RESERVATION, at);
    }

    public TransitionResult<VehicleTracker, Action> startRide(Instant at) {
        if (state != VehicleState.AVAILABLE && state != VehicleState.RESERVED) {
            return rejected(Action.START_RIDE, "Cannot start ride from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, VehicleState.IN_USE, lastKnownZone, batteryLowPending, withdrawnAt, at));
    }

    public TransitionResult<VehicleTracker, Action> finishRide(ZoneId destinationZone, Instant at) {
        if (state != VehicleState.IN_USE) {
            return rejected(Action.FINISH_RIDE, "Cannot finish ride from state " + state);
        }
        VehicleState nextState = batteryLowPending ? VehicleState.LOW_BATTERY : VehicleState.AVAILABLE;
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, nextState, destinationZone, false, null, at));
    }

    public TransitionResult<VehicleTracker, Action> reportLowBattery(Instant at) {
        return switch (state) {
            case AVAILABLE -> transitioned(new VehicleTracker(
                    vehicleId, vehicleType, VehicleState.LOW_BATTERY, lastKnownZone, false, withdrawnAt, at));
            case RESERVED, IN_USE -> transitioned(new VehicleTracker(
                    vehicleId, vehicleType, state, lastKnownZone, true, withdrawnAt, at));
            case LOW_BATTERY, WITHDRAWN, CHARGING, REPAIRING, READY_FOR_SERVICE, RETIRED -> transitioned(
                    new VehicleTracker(
                            vehicleId, vehicleType, state, lastKnownZone, batteryLowPending, withdrawnAt, at));
        };
    }

    public TransitionResult<VehicleTracker, Action> withdrawForMaintenance(ZoneId zoneId, Instant at) {
        if (state != VehicleState.AVAILABLE && state != VehicleState.LOW_BATTERY) {
            return rejected(Action.WITHDRAW_FOR_MAINTENANCE, "Cannot withdraw vehicle from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, VehicleState.WITHDRAWN, zoneId, false, at, at));
    }

    public TransitionResult<VehicleTracker, Action> returnToService(ZoneId returnZone, Instant at) {
        if (state != VehicleState.WITHDRAWN
                && state != VehicleState.CHARGING
                && state != VehicleState.REPAIRING
                && state != VehicleState.READY_FOR_SERVICE) {
            return rejected(Action.RETURN_TO_SERVICE, "Cannot return vehicle to service from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, VehicleState.AVAILABLE, returnZone, false, null, at));
    }

    public TransitionResult<VehicleTracker, Action> relocate(ZoneId targetZone, Instant at) {
        if (state != VehicleState.AVAILABLE && state != VehicleState.LOW_BATTERY) {
            return rejected(Action.RELOCATE, "Cannot relocate vehicle from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, state, targetZone, batteryLowPending, withdrawnAt, at));
    }

    public TransitionResult<VehicleTracker, Action> retire(Instant at) {
        if (state != VehicleState.WITHDRAWN
                && state != VehicleState.CHARGING
                && state != VehicleState.REPAIRING
                && state != VehicleState.READY_FOR_SERVICE) {
            return rejected(Action.RETIRE, "Cannot retire vehicle from state " + state);
        }
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, VehicleState.RETIRED, lastKnownZone, false, null, at));
    }

    private TransitionResult<VehicleTracker, Action> releaseReservation(Action action, Instant at) {
        if (state != VehicleState.RESERVED) {
            return rejected(action, "Cannot release reservation from state " + state);
        }
        VehicleState nextState = batteryLowPending ? VehicleState.LOW_BATTERY : VehicleState.AVAILABLE;
        return transitioned(new VehicleTracker(
                vehicleId, vehicleType, nextState, lastKnownZone, false, withdrawnAt, at));
    }

    private static TransitionResult<VehicleTracker, Action> transitioned(VehicleTracker next) {
        return new TransitionResult.Transitioned<>(next);
    }

    private static TransitionResult<VehicleTracker, Action> rejected(Action action, String reason) {
        return new TransitionResult.Rejected<>(action, reason);
    }
}
