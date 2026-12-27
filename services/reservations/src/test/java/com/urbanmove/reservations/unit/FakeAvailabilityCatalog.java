package com.urbanmove.reservations.unit;

import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Fake en memoria de `AvailabilityCatalog` para tests unitarios sin red. */
public final class FakeAvailabilityCatalog implements AvailabilityCatalog {

    private final Map<VehicleId, VehicleCheckResult> responses = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile boolean down;

    public void putAvailable(VehicleId vehicleId, VehicleType type, ZoneId zoneId) {
        responses.put(vehicleId, new VehicleCheckResult.Available(type, zoneId));
    }

    public void putState(VehicleId vehicleId, VehicleState state) {
        responses.put(vehicleId, new VehicleCheckResult.NotAvailable(state));
    }

    public void remove(VehicleId vehicleId) {
        responses.remove(vehicleId);
    }

    public void down(boolean value) {
        this.down = value;
    }

    public int calls() {
        return calls.get();
    }

    public void resetCalls() {
        calls.set(0);
    }

    @Override
    public VehicleCheckResult checkVehicle(VehicleId vehicleId) {
        calls.incrementAndGet();
        if (down) {
            return new VehicleCheckResult.Unavailable();
        }
        return responses.getOrDefault(vehicleId, new VehicleCheckResult.NotFound());
    }
}
