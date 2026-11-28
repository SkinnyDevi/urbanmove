package com.urbanmove.telemetry.unit;

import com.urbanmove.telemetry.application.ConcurrentUpdateException;
import com.urbanmove.telemetry.application.DuplicateEventException;
import com.urbanmove.telemetry.application.EventMetadata;
import com.urbanmove.telemetry.application.EventOutcome;
import com.urbanmove.telemetry.application.port.OutgoingEvent;
import com.urbanmove.telemetry.application.port.ProcessedEvents;
import com.urbanmove.telemetry.application.port.ReadingWriter;
import com.urbanmove.telemetry.application.port.TelemetryEventWriter;
import com.urbanmove.telemetry.application.port.TelemetryReader;
import com.urbanmove.telemetry.application.port.VehicleChange;
import com.urbanmove.telemetry.domain.VehicleId;
import com.urbanmove.telemetry.domain.VehicleTelemetry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Almacén en memoria con las mismas condiciones que los adaptadores de DynamoDB. */
final class InMemoryTelemetryStore implements TelemetryReader, TelemetryEventWriter, ReadingWriter, ProcessedEvents {
    private final Map<VehicleId, VehicleTelemetry.Snapshot> vehicles = new HashMap<>();
    final Map<UUID, EventOutcome> processed = new HashMap<>();
    final List<OutgoingEvent> outbox = new ArrayList<>();
    int conflictsToSimulate;

    @Override
    public synchronized Optional<VehicleTelemetry> findById(VehicleId id) {
        return Optional.ofNullable(vehicles.get(id)).map(VehicleTelemetry::rehydrate);
    }

    @Override
    public synchronized void apply(List<VehicleChange> changes, EventMetadata event) {
        if (processed.containsKey(event.eventId())) {
            throw new DuplicateEventException(event.eventId());
        }
        for (VehicleChange change : changes) {
            check(change.vehicle(), change.expectedVersion());
        }
        for (VehicleChange change : changes) {
            long next = change.expectedVersion() == null ? 0 : change.expectedVersion() + 1;
            vehicles.put(change.vehicle().vehicleId(), withVersion(change.vehicle().snapshot(), next));
        }
        processed.put(event.eventId(), EventOutcome.APPLIED);
    }

    @Override
    public synchronized void markProcessed(EventMetadata event, EventOutcome outcome) {
        if (processed.putIfAbsent(event.eventId(), outcome) != null) {
            throw new DuplicateEventException(event.eventId());
        }
    }

    @Override
    public synchronized boolean registerIfAbsent(VehicleTelemetry vehicle) {
        return vehicles.putIfAbsent(vehicle.vehicleId(), vehicle.snapshot()) == null;
    }

    @Override
    public synchronized void save(VehicleTelemetry vehicle, long expectedVersion, List<OutgoingEvent> events) {
        if (conflictsToSimulate > 0) {
            conflictsToSimulate--;
            throw new ConcurrentUpdateException(vehicle.vehicleId());
        }
        check(vehicle, expectedVersion);
        vehicles.put(vehicle.vehicleId(), withVersion(vehicle.snapshot(), expectedVersion + 1));
        outbox.addAll(events);
    }

    @Override
    public synchronized boolean isProcessed(UUID eventId) {
        return processed.containsKey(eventId);
    }

    private void check(VehicleTelemetry vehicle, Long expectedVersion) {
        VehicleTelemetry.Snapshot stored = vehicles.get(vehicle.vehicleId());
        boolean ok = expectedVersion == null ? stored == null : stored != null && stored.version() == expectedVersion;
        if (!ok) {
            throw new ConcurrentUpdateException(vehicle.vehicleId());
        }
    }

    private static VehicleTelemetry.Snapshot withVersion(VehicleTelemetry.Snapshot s, long version) {
        return new VehicleTelemetry.Snapshot(s.vehicleId(), s.vehicleType(), s.zoneId(), s.batteryLevel(), s.location(),
                s.odometerKm(), s.odometerAtService(), s.ridesSinceService(), s.batteryAlert(), s.lastReadingAt(),
                s.lastServiceAt(), version);
    }
}
