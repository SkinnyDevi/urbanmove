package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleType;
import com.urbanmove.telemetry.domain.ZoneId;
import java.util.List;
import java.util.Objects;

/** Hechos de otros servicios que cambian la telemetría de uno o varios vehículos. */
public sealed interface TelemetryEvent {
    List<VehicleId> vehicleIds();

    record Purchased(VehicleId vehicleId, VehicleType vehicleType, ZoneId initialZone) implements TelemetryEvent {
        public Purchased {
            Objects.requireNonNull(vehicleId);
            Objects.requireNonNull(vehicleType);
            Objects.requireNonNull(initialZone);
        }

        public List<VehicleId> vehicleIds() {
            return List.of(vehicleId);
        }
    }

    record RideFinished(VehicleId vehicleId, ZoneId destination) implements TelemetryEvent {
        public List<VehicleId> vehicleIds() {
            return List.of(vehicleId);
        }
    }

    record Relocated(List<VehicleId> vehicleIds, ZoneId targetZone) implements TelemetryEvent {
        public Relocated {
            vehicleIds = List.copyOf(vehicleIds);
            Objects.requireNonNull(targetZone);
        }
    }

    record ReturnedToService(VehicleId vehicleId, ZoneId zone) implements TelemetryEvent {
        public List<VehicleId> vehicleIds() {
            return List.of(vehicleId);
        }
    }
}
