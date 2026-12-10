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
        Instant ts = event.timestamp();
        switch (event.eventType()) {
            case "VehiclePurchased" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
                ZoneId initialZone = PayloadReader.zoneId(payload, "initialZoneId");
                vehicles.put(vehicleId, VehicleTracker.purchased(vehicleId, vehicleType, initialZone, ts));
            }
            case "VehicleReserved" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.reserve(ts));
                }
            }
            case "ReservationCancelled" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.cancelReservation(ts));
                }
            }
            case "ReservationExpired" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.expireReservation(ts));
                }
            }
            case "RideStarted" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.startRide(ts));
                }
            }
            case "RideFinished" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                ZoneId destinationZone = PayloadReader.zoneId(payload, "destinationZoneId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.finishRide(destinationZone, ts));
                }
            }
            case "VehicleBatteryLow" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.reportLowBattery(ts));
                }
            }
            case "VehicleWithdrawnForMaintenance" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                ZoneId zoneId = PayloadReader.zoneId(payload, "zoneId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.withdrawForMaintenance(zoneId, ts));
                }
            }
            case "VehicleReturnedToService" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                ZoneId returnZone = PayloadReader.zoneId(payload, "zoneId");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current != null) {
                    applyTransition(vehicles, current.returnToService(returnZone, ts));
                }
            }
            case "RelocationOrderCompleted" -> {
                ZoneId targetZone = PayloadReader.zoneId(payload, "targetZoneId");
                for (String rawVehicleId : PayloadReader.requiredStringList(payload, "vehicleIds")) {
                    VehicleId vehicleId = new VehicleId(rawVehicleId);
                    VehicleTracker current = vehicles.get(vehicleId);
                    if (current != null) {
                        applyTransition(vehicles, current.relocate(targetZone, ts));
                    }
                }
            }
            case "VehicleRetired" -> {
                VehicleId vehicleId = PayloadReader.vehicleId(payload, "vehicleId");
                VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
                VehicleTracker current = vehicles.get(vehicleId);
                if (current == null) {
                    vehicles.put(vehicleId, new VehicleTracker(
                            vehicleId, vehicleType, VehicleState.RETIRED, ZoneRef.NONE, false, null, ts));
                } else {
                    applyTransition(vehicles, current.retire(ts));
                }
            }
            default -> {
                // Eventos no relacionados con el estado de flota (UserRegistered, DemandHotspotDetected, etc.)
            }
        }
    }

    private static void applyTransition(
            Map<VehicleId, VehicleTracker> vehicles,
            TransitionResult<VehicleTracker, VehicleTracker.Action> result) {
        if (result instanceof TransitionResult.Transitioned<VehicleTracker, VehicleTracker.Action> transitioned) {
            vehicles.put(transitioned.value().vehicleId(), transitioned.value());
        }
    }
}
