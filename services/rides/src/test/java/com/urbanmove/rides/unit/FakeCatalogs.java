package com.urbanmove.rides.unit;

import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import com.urbanmove.rides.architecture.ports.out.zones.ZonesCatalog;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Dobles en memoria de los catálogos HTTP con contadores de llamadas para verificar el cortocircuito de idempotencia. */
final class FakeCatalogs implements ReservationsCatalog, AvailabilityCatalog, ZonesCatalog {

    final AtomicInteger getReservationCalls = new AtomicInteger();
    final AtomicInteger getVehicleHoldCalls = new AtomicInteger();
    final AtomicInteger checkVehicleCalls = new AtomicInteger();
    final AtomicInteger checkZoneCalls = new AtomicInteger();

    private final Map<ReservationId, ReservationLookupResult> reservations = new HashMap<>();
    private final Map<VehicleId, VehicleHoldLookupResult> holds = new HashMap<>();
    private final Map<VehicleId, VehicleCheckResult> availability = new HashMap<>();
    private final Set<ZoneId> existingZones = new HashSet<>();
    private boolean zonesUnavailable;
    private boolean reservationsUnavailable;
    private boolean availabilityUnavailable;

    void putReservation(ReservationId id, ReservationLookupResult result) {
        reservations.put(id, result);
    }

    void putHold(VehicleId vehicleId, VehicleHoldLookupResult result) {
        holds.put(vehicleId, result);
    }

    void putVehicle(VehicleId vehicleId, VehicleCheckResult result) {
        availability.put(vehicleId, result);
    }

    void addZone(ZoneId zoneId) {
        existingZones.add(zoneId);
    }

    void setZonesUnavailable(boolean unavailable) {
        this.zonesUnavailable = unavailable;
    }

    void setReservationsUnavailable(boolean unavailable) {
        this.reservationsUnavailable = unavailable;
    }

    void setAvailabilityUnavailable(boolean unavailable) {
        this.availabilityUnavailable = unavailable;
    }

    void resetCounters() {
        getReservationCalls.set(0);
        getVehicleHoldCalls.set(0);
        checkVehicleCalls.set(0);
        checkZoneCalls.set(0);
    }

    @Override
    public ReservationLookupResult getReservation(ReservationId reservationId) {
        getReservationCalls.incrementAndGet();
        if (reservationsUnavailable) {
            return new ReservationLookupResult.Unavailable();
        }
        return reservations.getOrDefault(reservationId, new ReservationLookupResult.NotFound());
    }

    @Override
    public VehicleHoldLookupResult getVehicleHold(VehicleId vehicleId) {
        getVehicleHoldCalls.incrementAndGet();
        if (reservationsUnavailable) {
            return new VehicleHoldLookupResult.Unavailable();
        }
        return holds.getOrDefault(vehicleId, new VehicleHoldLookupResult.Free());
    }

    @Override
    public VehicleCheckResult checkVehicle(VehicleId vehicleId) {
        checkVehicleCalls.incrementAndGet();
        if (availabilityUnavailable) {
            return new VehicleCheckResult.Unavailable();
        }
        return availability.getOrDefault(vehicleId, new VehicleCheckResult.NotFound());
    }

    @Override
    public ZoneLookupResult checkZone(ZoneId zoneId) {
        checkZoneCalls.incrementAndGet();
        if (zonesUnavailable) {
            return new ZoneLookupResult.Unavailable();
        }
        return existingZones.contains(zoneId) ? new ZoneLookupResult.Exists() : new ZoneLookupResult.NotFound();
    }
}
