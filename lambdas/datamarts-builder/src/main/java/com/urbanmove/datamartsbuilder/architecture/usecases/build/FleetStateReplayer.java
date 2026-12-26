package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.TransitionResult;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneRef;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;

import java.time.Instant;
import java.util.Map;

/** Aplica eventos del ciclo de vida sobre la proyección en memoria de VehicleTracker. */
final class FleetStateReplayer {

    private FleetStateReplayer() {
    }

    static void apply(Map<VehicleId, VehicleTracker> vehicles, TrustedEvent event) {
        Map<String, Object> payload = event.payload();
        Instant timestamp = event.timestamp();
        switch (event.eventType()) {
            case "VehiclePurchased" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
                ZoneId initialZone = PayloadReader.zoneId(payload, "initialZoneId");
                vehicles.put(vehicleId, VehicleTracker.purchased(vehicleId, vehicleType, initialZone, timestamp));
            }
            case "VehicleReserved" -> transitionVehicle(
                    vehicles, PayloadReader.vehicleId(payload, "vehicleId"), tracker -> tracker.reserve(timestamp));
            case "ReservationCancelled" -> transitionVehicle(
                    vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                    tracker -> tracker.cancelReservation(timestamp));
            case "ReservationExpired" -> transitionVehicle(
                    vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                    tracker -> tracker.expireReservation(timestamp));
            case "RideStarted" -> transitionVehicle(
                    vehicles, PayloadReader.vehicleId(payload, "vehicleId"), tracker -> tracker.startRide(timestamp));
            case "RideFinished" -> {
                ZoneId destinationZone = PayloadReader.zoneId(payload, "destinationZoneId");
                transitionVehicle(
                        vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                        tracker -> tracker.finishRide(destinationZone, timestamp));
            }
            case "VehicleBatteryLow" -> transitionVehicle(
                    vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                    tracker -> tracker.reportLowBattery(timestamp));
            case "VehicleWithdrawnForMaintenance" -> {
                ZoneId zoneId = PayloadReader.zoneId(payload, "zoneId");
                transitionVehicle(
                        vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                        tracker -> tracker.withdrawForMaintenance(zoneId, timestamp));
            }
            case "VehicleReturnedToService" -> {
                ZoneId returnZone = PayloadReader.zoneId(payload, "zoneId");
                transitionVehicle(
                        vehicles, PayloadReader.vehicleId(payload, "vehicleId"),
                        tracker -> tracker.returnToService(returnZone, timestamp));
            }
            case "RelocationOrderCompleted" -> {
                ZoneId targetZone = PayloadReader.zoneId(payload, "targetZoneId");
                for (String rawVehicleId : PayloadReader.requiredStringList(payload, "vehicleIds"))
                    transitionVehicle(
                            vehicles, new VehicleId(rawVehicleId),
                            tracker -> tracker.relocate(targetZone, timestamp));
            }
            case "VehicleRetired" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current == null)
                    vehicles.put(vehicleId, new VehicleTracker(
                            vehicleId, vehicleType, VehicleState.RETIRED, ZoneRef.NONE, false, null, timestamp));
                else
                    applyTransition(vehicles, current.retire(timestamp));
            }
            default -> {
            }
        }
    }

    private static void transitionVehicle(
            Map<VehicleId, VehicleTracker> vehicles,
            VehicleId vehicleId,
            java.util.function.Function<VehicleTracker, TransitionResult<VehicleTracker, VehicleTracker.Action>> action) {
        VehicleTracker current = vehicles.get(vehicleId);
        if (current != null)
            applyTransition(vehicles, action.apply(current));
    }

    private static void applyTransition(
            Map<VehicleId, VehicleTracker> vehicles,
            TransitionResult<VehicleTracker, VehicleTracker.Action> result) {
        if (result instanceof TransitionResult.Transitioned<VehicleTracker, VehicleTracker.Action> transitioned)
            vehicles.put(transitioned.value().vehicleId(), transitioned.value());
    }
}
