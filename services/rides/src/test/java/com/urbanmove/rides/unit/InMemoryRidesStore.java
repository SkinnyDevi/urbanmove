package com.urbanmove.rides.unit;

import com.urbanmove.rides.architecture.model.ride.PageRequest;
import com.urbanmove.rides.architecture.model.ride.RideFilter;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.ports.in.ride.ListRides;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Doble en memoria de persistencia e idempotencia para pruebas unitarias puras de casos de uso. */
final class InMemoryRidesStore implements IdempotencyStore, RideReader, RideWriter {

    private final Map<RideId, Ride> rides = new HashMap<>();
    private final Map<VehicleId, RideId> vehicleLocks = new HashMap<>();
    private final Map<UserId, RideId> userLocks = new HashMap<>();
    private final Map<UUID, IdempotencyRecord> idempotency = new HashMap<>();
    private Runnable concurrentWinner;

    /** Simula que otra petición confirma `winner` justo antes y agota los reintentos de la siguiente escritura. */
    void loseNextWriteTo(Runnable winner) {
        this.concurrentWinner = winner;
    }

    private boolean losesToConcurrentWriter() {
        if (concurrentWinner == null) {
            return false;
        }
        Runnable winner = concurrentWinner;
        concurrentWinner = null;
        winner.run();
        return true;
    }

    @Override
    public Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
        IdempotencyRecord record = idempotency.get(idempotencyKey);
        return record == null ? new Lookup.NotFound<>() : new Lookup.Found<>(record);
    }

    @Override
    public Lookup<Ride> findById(RideId rideId) {
        Ride ride = rides.get(rideId);
        return ride == null ? new Lookup.NotFound<>() : new Lookup.Found<>(ride);
    }

    @Override
    public Lookup<RideId> findActiveVehicleRide(VehicleId vehicleId) {
        RideId id = vehicleLocks.get(vehicleId);
        return id == null ? new Lookup.NotFound<>() : new Lookup.Found<>(id);
    }

    @Override
    public Lookup<RideId> findActiveUserRide(UserId userId) {
        RideId id = userLocks.get(userId);
        return id == null ? new Lookup.NotFound<>() : new Lookup.Found<>(id);
    }

    @Override
    public ListOutcome list(RideFilter filter, PageRequest page) {
        if (page.cursor().isPresent() && "bad-cursor".equals(page.cursor().get())) {
            return new ListOutcome.InvalidCursor();
        }
        String before = page.cursor().orElse(null);
        List<Ride> filtered = rides.values().stream()
                .filter(r -> filter.userId().isEmpty() || r.userId().equals(filter.userId().get()))
                .filter(r -> filter.states().isEmpty() || filter.states().contains(stateOf(r)))
                .filter(r -> filter.vehicleId().isEmpty() || r.vehicleId().equals(filter.vehicleId().get()))
                .filter(r -> filter.originZoneId().isEmpty() || r.originZoneId().equals(filter.originZoneId().get()))
                .filter(r -> filter.destinationZoneId().isEmpty()
                        || (r instanceof FinishedRide f && f.destinationZoneId().equals(filter.destinationZoneId().get())))
                .filter(r -> before == null || sortKey(r).compareTo(before) < 0)
                .sorted(Comparator.comparing(InMemoryRidesStore::sortKey).reversed())
                .toList();

        boolean hasMore = filtered.size() > page.limit();
        List<Ride> items = hasMore ? filtered.subList(0, page.limit()) : filtered;
        Optional<String> next = hasMore ? Optional.of(sortKey(items.getLast())) : Optional.empty();
        return new ListOutcome.Listed(new ListRides.RidePage(items, next));
    }

    @Override
    public StartOutcome start(
            ActiveRide ride,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        if (losesToConcurrentWriter()) {
            return new StartOutcome.ConcurrentConflict();
        }
        if (idempotency.containsKey(idempotencyKey)) {
            return new StartOutcome.IdempotencyKeyConflict();
        }
        if (vehicleLocks.containsKey(ride.vehicleId())) {
            return new StartOutcome.VehicleRideConflict();
        }
        if (userLocks.containsKey(ride.userId())) {
            return new StartOutcome.UserRideConflict();
        }
        rides.put(ride.rideId(), ride);
        vehicleLocks.put(ride.vehicleId(), ride.rideId());
        userLocks.put(ride.userId(), ride.rideId());
        idempotency.put(idempotencyKey, idempotencyRecord);
        return new StartOutcome.Created();
    }

    @Override
    public FinishOutcome finish(
            FinishedRide ride,
            long expectedVersion,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        if (losesToConcurrentWriter()) {
            return new FinishOutcome.ConcurrentConflict();
        }
        if (idempotency.containsKey(idempotencyKey)) {
            return new FinishOutcome.IdempotencyKeyConflict();
        }
        Ride existing = rides.get(ride.rideId());
        if (!(existing instanceof ActiveRide) || existing.version() != expectedVersion) {
            return new FinishOutcome.VersionConflict();
        }
        rides.put(ride.rideId(), ride);
        vehicleLocks.remove(ride.vehicleId(), ride.rideId());
        userLocks.remove(ride.userId(), ride.rideId());
        idempotency.put(idempotencyKey, idempotencyRecord);
        return new FinishOutcome.Finished();
    }

    private static RideFilter.State stateOf(Ride ride) {
        return ride instanceof ActiveRide ? RideFilter.State.ACTIVE : RideFilter.State.FINISHED;
    }

    private static String sortKey(Ride ride) {
        return ride.startedAt().toString() + "#" + ride.rideId().value();
    }
}
