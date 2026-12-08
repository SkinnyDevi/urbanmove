package com.urbanmove.reservations.unit;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Fake transaccional en memoria (Liskov) con las mismas condiciones atómicas que DynamoReservationWriter. */
public final class InMemoryReservationsStore
        implements ReservationReader, ReservationWriter, IdempotencyStore, ProcessedEvents {

    private final Map<ReservationId, Reservation> reservations = new HashMap<>();
    private final Map<VehicleId, VehicleHold.Active> vehicleHolds = new HashMap<>();
    private final Map<UserId, UserHold> userHolds = new HashMap<>();
    private final Map<VehicleId, ActiveRideMarker> activeRides = new HashMap<>();
    private final Map<RideId, EndedRideTombstone> endedRides = new HashMap<>();
    private final Map<UUID, IdempotencyRecord> idempotency = new HashMap<>();
    private final Set<UUID> processed = new HashSet<>();
    private final Set<ReservationId> quarantinedHolds = new HashSet<>();
    private final List<EventDispatcher.OutgoingEvent> outbox = new ArrayList<>();

    private Runnable beforeNextCreate;
    private Runnable beforeNextCancel;
    private Runnable beforeNextApplyRideStarted;
    private Runnable onEachExpire;
    private Runnable onEachCandidateQuery;
    private Runnable onEachQuarantine;

    public synchronized void beforeNextCreate(Runnable hook) {
        this.beforeNextCreate = hook;
    }

    public synchronized void beforeNextCancel(Runnable hook) {
        this.beforeNextCancel = hook;
    }

    public synchronized void beforeNextApplyRideStarted(Runnable hook) {
        this.beforeNextApplyRideStarted = hook;
    }

    public synchronized void onEachExpire(Runnable hook) {
        this.onEachExpire = hook;
    }

    public synchronized void onEachCandidateQuery(Runnable hook) {
        this.onEachCandidateQuery = hook;
    }

    public synchronized void onEachQuarantine(Runnable hook) {
        this.onEachQuarantine = hook;
    }

    public synchronized boolean isQuarantined(ReservationId reservationId) {
        return quarantinedHolds.contains(reservationId);
    }

    public synchronized void seedReservation(Reservation reservation, boolean withHolds) {
        reservations.put(reservation.reservationId(), reservation);
        if (withHolds && reservation instanceof Reservation.Active active) {
            vehicleHolds.put(
                    active.vehicleId(),
                    new VehicleHold.Active(
                            active.vehicleId(), active.reservationId(), active.userId(), active.expiresAt()));
            userHolds.put(
                    active.userId(),
                    new UserHold(active.userId(), active.reservationId(), active.vehicleId(), active.expiresAt()));
        }
    }

    public synchronized void seedVehicleHold(VehicleHold.Active hold) {
        vehicleHolds.put(hold.vehicleId(), hold);
    }

    public synchronized void seedUserHold(UserHold hold) {
        userHolds.put(hold.userId(), hold);
    }

    public synchronized void removeVehicleHold(VehicleId vehicleId) {
        vehicleHolds.remove(vehicleId);
    }

    public synchronized void removeUserHold(UserId userId) {
        userHolds.remove(userId);
    }

    public synchronized void seedActiveRide(ActiveRideMarker marker) {
        activeRides.put(marker.vehicleId(), marker);
    }

    public synchronized void seedEndedRide(EndedRideTombstone tombstone) {
        endedRides.put(tombstone.rideId(), tombstone);
    }

    public synchronized List<EventDispatcher.OutgoingEvent> outbox() {
        return List.copyOf(outbox);
    }

    @Override
    public synchronized Lookup<IdempotencyRecord> find(UUID idempotencyKey) {
        IdempotencyRecord record = idempotency.get(idempotencyKey);
        return record == null ? new Lookup.NotFound<>() : new Lookup.Found<>(record);
    }

    @Override
    public synchronized boolean exists(UUID eventId) {
        return processed.contains(eventId);
    }

    @Override
    public synchronized MarkOutcome markProcessed(UUID eventId, String eventType, Instant processedAt) {
        return processed.add(eventId) ? MarkOutcome.MARKED : MarkOutcome.DUPLICATE;
    }

    @Override
    public synchronized Lookup<Reservation> findById(ReservationId reservationId) {
        Reservation reservation = reservations.get(reservationId);
        return reservation == null ? new Lookup.NotFound<>() : new Lookup.Found<>(reservation);
    }

    @Override
    public synchronized VehicleHold findVehicleHold(VehicleId vehicleId) {
        VehicleHold.Active hold = vehicleHolds.get(vehicleId);
        return hold == null ? new VehicleHold.Empty(vehicleId) : hold;
    }

    @Override
    public synchronized Lookup<UserHold> findUserHold(UserId userId) {
        UserHold hold = userHolds.get(userId);
        return hold == null ? new Lookup.NotFound<>() : new Lookup.Found<>(hold);
    }

    @Override
    public synchronized Lookup<ActiveRideMarker> findActiveRide(VehicleId vehicleId) {
        ActiveRideMarker marker = activeRides.get(vehicleId);
        return marker == null ? new Lookup.NotFound<>() : new Lookup.Found<>(marker);
    }

    @Override
    public synchronized Lookup<EndedRideTombstone> findEndedRide(RideId rideId) {
        EndedRideTombstone tombstone = endedRides.get(rideId);
        return tombstone == null ? new Lookup.NotFound<>() : new Lookup.Found<>(tombstone);
    }

    @Override
    public synchronized ListOutcome list(SearchQuery query) {
        int offset = 0;
        if (query.cursor().isPresent()) {
            try {
                offset = Integer.parseInt(query.cursor().get());
                if (offset < 0) {
                    return new ListOutcome.InvalidCursor();
                }
            } catch (NumberFormatException e) {
                return new ListOutcome.InvalidCursor();
            }
        }

        List<Reservation> matched = reservations.values().stream()
                .map(r -> r.projectIfExpired(query.now()))
                .filter(r -> query.userId().isEmpty() || r.userId().equals(query.userId().get()))
                .filter(r -> query.vehicleId().isEmpty() || r.vehicleId().equals(query.vehicleId().get()))
                .filter(r -> query.zoneId().isEmpty() || r.zoneId().equals(query.zoneId().get()))
                .filter(r -> query.statuses().isEmpty() || query.statuses().contains(stateOf(r)))
                .sorted(Comparator.comparing(Reservation::reservedAt).reversed()
                        .thenComparing(r -> r.reservationId().value(), Comparator.reverseOrder()))
                .toList();

        if (offset >= matched.size()) {
            return new ListOutcome.Listed(new ReservationPage(List.of(), Optional.empty()));
        }
        int end = Math.min(offset + query.limit(), matched.size());
        List<Reservation> slice = matched.subList(offset, end);
        Optional<String> nextCursor = end < matched.size() ? Optional.of(String.valueOf(end)) : Optional.empty();
        return new ListOutcome.Listed(new ReservationPage(slice, nextCursor));
    }

    @Override
    public synchronized ExpirationCandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken) {
        if (onEachCandidateQuery != null) {
            onEachCandidateQuery.run();
        }
        String afterKey = continuationToken.orElse("");
        List<Reservation.Active> all = reservations.values().stream()
                .filter(Reservation.Active.class::isInstance)
                .map(Reservation.Active.class::cast)
                .filter(a -> !quarantinedHolds.contains(a.reservationId()))
                .filter(a -> !upToInclusive.isBefore(a.expiresAt()))
                .filter(a -> afterKey.isEmpty() || expirationSortKey(a).compareTo(afterKey) > 0)
                .sorted(Comparator.comparing(InMemoryReservationsStore::expirationSortKey))
                .toList();

        if (all.isEmpty()) {
            return new ExpirationCandidatePage(List.of(), Optional.empty());
        }
        int end = Math.min(pageLimit, all.size());
        List<Reservation.Active> slice = all.subList(0, end);
        Optional<String> next = end < all.size()
                ? Optional.of(expirationSortKey(slice.get(slice.size() - 1)))
                : Optional.empty();
        return new ExpirationCandidatePage(slice, next);
    }

    private static String expirationSortKey(Reservation.Active active) {
        return active.expiresAt().toString() + "#" + active.reservationId().value();
    }

    @Override
    public synchronized CreateOutcome create(
            Reservation.Active reservation,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        if (beforeNextCreate != null) {
            Runnable hook = beforeNextCreate;
            beforeNextCreate = null;
            hook.run();
        }
        // Orden de prioridad §1.5: 4 (IDEMPOTENCY) -> 3 (VEHICLE#RIDE) -> 1 (VEHICLE#HOLD) -> 2 (USER#HOLD)
        if (idempotency.containsKey(idempotencyKey)) {
            return new CreateOutcome.IdempotencyKeyConflict();
        }
        ActiveRideMarker activeRide = activeRides.get(reservation.vehicleId());
        if (activeRide != null && !(activeRide.expiresAt().getEpochSecond() < now.getEpochSecond())) {
            return new CreateOutcome.VehicleInUseConflict();
        }
        if (vehicleHolds.containsKey(reservation.vehicleId())) {
            return new CreateOutcome.VehicleHoldConflict();
        }
        if (userHolds.containsKey(reservation.userId())) {
            return new CreateOutcome.UserHoldConflict();
        }
        if (reservations.containsKey(reservation.reservationId())) {
            throw new IllegalStateException("Duplicate reservationId: " + reservation.reservationId().value());
        }

        reservations.put(reservation.reservationId(), reservation);
        vehicleHolds.put(
                reservation.vehicleId(),
                new VehicleHold.Active(
                        reservation.vehicleId(),
                        reservation.reservationId(),
                        reservation.userId(),
                        reservation.expiresAt()));
        userHolds.put(
                reservation.userId(),
                new UserHold(
                        reservation.userId(),
                        reservation.reservationId(),
                        reservation.vehicleId(),
                        reservation.expiresAt()));
        idempotency.put(idempotencyKey, idempotencyRecord);
        outbox.addAll(events);
        return new CreateOutcome.Created();
    }

    @Override
    public synchronized CancelOutcome cancel(
            Reservation.Cancelled cancelled,
            long expectedVersion,
            Instant now,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events) {
        if (beforeNextCancel != null) {
            Runnable hook = beforeNextCancel;
            beforeNextCancel = null;
            hook.run();
        }
        // Orden de prioridad §1.5: 3 (IDEMPOTENCY) -> 0/1/2 (StateOrVersionConflict)
        if (idempotency.containsKey(idempotencyKey)) {
            return new CancelOutcome.IdempotencyKeyConflict();
        }
        Reservation existing = reservations.get(cancelled.reservationId());
        if (!(existing instanceof Reservation.Active active)
                || active.version() != expectedVersion
                || !active.expiresAt().isAfter(now)) {
            return new CancelOutcome.StateOrVersionConflict();
        }
        VehicleHold.Active vehHold = vehicleHolds.get(cancelled.vehicleId());
        if (vehHold != null && !vehHold.reservationId().equals(cancelled.reservationId())) {
            return new CancelOutcome.StateOrVersionConflict();
        }
        UserHold usrHold = userHolds.get(cancelled.userId());
        if (usrHold != null && !usrHold.reservationId().equals(cancelled.reservationId())) {
            return new CancelOutcome.StateOrVersionConflict();
        }

        reservations.put(cancelled.reservationId(), cancelled);
        vehicleHolds.remove(cancelled.vehicleId());
        userHolds.remove(cancelled.userId());
        idempotency.put(idempotencyKey, idempotencyRecord);
        outbox.addAll(events);
        return new CancelOutcome.Cancelled();
    }

    @Override
    public synchronized ExpireOutcome expire(
            Reservation.Expired expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events) {
        if (onEachExpire != null) {
            onEachExpire.run();
        }
        Reservation existing = reservations.get(expired.reservationId());
        if (!(existing instanceof Reservation.Active active) || active.version() != expectedVersion) {
            return new ExpireOutcome.AlreadyClosedOrModified();
        }
        VehicleHold.Active vehHold = vehicleHolds.get(expired.vehicleId());
        if (vehHold != null && !vehHold.reservationId().equals(expired.reservationId())) {
            return new ExpireOutcome.BrokenHoldInvariant();
        }
        UserHold usrHold = userHolds.get(expired.userId());
        if (usrHold != null && !usrHold.reservationId().equals(expired.reservationId())) {
            return new ExpireOutcome.BrokenHoldInvariant();
        }

        reservations.put(expired.reservationId(), expired);
        vehicleHolds.remove(expired.vehicleId());
        userHolds.remove(expired.userId());
        outbox.addAll(events);
        return new ExpireOutcome.Expired();
    }

    @Override
    public synchronized void quarantineBrokenHold(Reservation.Active reservation) {
        if (onEachQuarantine != null) {
            onEachQuarantine.run();
        }
        Reservation existing = reservations.get(reservation.reservationId());
        if (existing instanceof Reservation.Active active && active.version() == reservation.version()) {
            quarantinedHolds.add(reservation.reservationId());
        }
    }

    @Override
    public synchronized RideStartedWriteOutcome applyRideStarted(RideStartedPlan plan) {
        if (beforeNextApplyRideStarted != null) {
            Runnable hook = beforeNextApplyRideStarted;
            beforeNextApplyRideStarted = null;
            hook.run();
        }
        // 1. Índice 0: PROCESSED#
        if (processed.contains(plan.eventId())) {
            return new RideStartedWriteOutcome.Duplicate();
        }
        // 2. R2: VEHICLE#RIDE + ConditionCheck RIDE_ENDED#
        if (plan.activeRideWrite().isPresent()) {
            ActiveRideWrite write = plan.activeRideWrite().get();
            if (endedRides.containsKey(write.rideId())) {
                return new RideStartedWriteOutcome.ActiveRideMarkerConflict();
            }
            ActiveRideMarker current = activeRides.get(write.vehicleId());
            if (current != null && !current.startedAt().isBefore(write.startedAt())) {
                return new RideStartedWriteOutcome.ActiveRideMarkerConflict();
            }
        }
        // 3. Guarda A1 sobre VEHICLE#HOLD
        if (plan.guardVehicleHoldAbsent().isPresent()
                && vehicleHolds.containsKey(plan.guardVehicleHoldAbsent().get())) {
            return new RideStartedWriteOutcome.HoldStateConflict();
        }
        // 4. Validación de todos los efectos (todo-o-nada)
        for (RideStartedEffect effect : plan.effects()) {
            Reservation target;
            long expectedVersion;
            switch (effect) {
                case RideStartedEffect.ConvertReservation c -> {
                    target = c.converted();
                    expectedVersion = c.expectedVersion();
                }
                case RideStartedEffect.CompensateReservation c -> {
                    target = c.cancelled();
                    expectedVersion = c.expectedVersion();
                }
                case RideStartedEffect.ExpireReservation e -> {
                    target = e.expired();
                    expectedVersion = e.expectedVersion();
                }
            }
            Reservation current = reservations.get(target.reservationId());
            if (!(current instanceof Reservation.Active active) || active.version() != expectedVersion) {
                return new RideStartedWriteOutcome.HoldStateConflict();
            }
            VehicleHold.Active vehHold = vehicleHolds.get(target.vehicleId());
            if (vehHold != null && !vehHold.reservationId().equals(target.reservationId())) {
                return new RideStartedWriteOutcome.HoldStateConflict();
            }
            UserHold usrHold = userHolds.get(target.userId());
            if (usrHold != null && !usrHold.reservationId().equals(target.reservationId())) {
                return new RideStartedWriteOutcome.HoldStateConflict();
            }
        }

        // Commit atómico
        processed.add(plan.eventId());
        if (plan.activeRideWrite().isPresent()) {
            ActiveRideWrite w = plan.activeRideWrite().get();
            activeRides.put(
                    w.vehicleId(),
                    new ActiveRideMarker(w.vehicleId(), w.rideId(), w.userId(), w.startedAt(), w.markerExpiresAt()));
        }
        for (RideStartedEffect effect : plan.effects()) {
            switch (effect) {
                case RideStartedEffect.ConvertReservation c -> {
                    reservations.put(c.converted().reservationId(), c.converted());
                    vehicleHolds.remove(c.converted().vehicleId());
                    userHolds.remove(c.converted().userId());
                }
                case RideStartedEffect.CompensateReservation c -> {
                    reservations.put(c.cancelled().reservationId(), c.cancelled());
                    vehicleHolds.remove(c.cancelled().vehicleId());
                    userHolds.remove(c.cancelled().userId());
                    outbox.add(c.event());
                }
                case RideStartedEffect.ExpireReservation e -> {
                    reservations.put(e.expired().reservationId(), e.expired());
                    vehicleHolds.remove(e.expired().vehicleId());
                    userHolds.remove(e.expired().userId());
                    outbox.add(e.event());
                }
            }
        }
        return new RideStartedWriteOutcome.Applied();
    }

    @Override
    public synchronized RideFinishedWriteOutcome applyRideFinished(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            Instant finishedAt,
            Instant processedAt) {
        if (processed.contains(eventId)) {
            return new RideFinishedWriteOutcome.Duplicate();
        }
        processed.add(eventId);
        endedRides.put(rideId, new EndedRideTombstone(rideId, vehicleId, finishedAt));
        ActiveRideMarker current = activeRides.get(vehicleId);
        if (current != null && !current.rideId().equals(rideId)) {
            return new RideFinishedWriteOutcome.MarkerOwnedByOtherRide();
        }
        activeRides.remove(vehicleId);
        return new RideFinishedWriteOutcome.MarkerReleasedOrAbsent();
    }

    private static StateFilter stateOf(Reservation reservation) {
        return switch (reservation) {
            case Reservation.Active ignored -> StateFilter.ACTIVE;
            case Reservation.Cancelled ignored -> StateFilter.CANCELLED;
            case Reservation.Expired ignored -> StateFilter.EXPIRED;
            case Reservation.Converted ignored -> StateFilter.CONVERTED;
        };
    }
}
