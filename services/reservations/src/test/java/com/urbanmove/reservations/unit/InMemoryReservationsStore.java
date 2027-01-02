package com.urbanmove.reservations.unit;

import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.CancelledReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ConvertedReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ExpiredReservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationDetails;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ReservationWindow;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.ListReservations;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationCandidates;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedEffect;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideStartedPlan;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Fake transaccional en memoria (Liskov) con las mismas condiciones atómicas que los escritores de DynamoDB. */
public final class InMemoryReservationsStore
        implements ReservationReader,
                ReservationWriter,
                ExpirationWriter,
                ExpirationCandidates,
                RideEventWriter,
                IdempotencyStore,
                ProcessedEvents {

    private final Map<ReservationId, Reservation> reservations = new HashMap<>();
    private final Map<VehicleId, ActiveHold> vehicleHolds = new HashMap<>();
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
    private int nextCreateConcurrentConflicts;
    private int nextCancelConcurrentConflicts;
    private int nextExpireConcurrentConflicts;
    private int nextApplyRideStartedHoldStateConflicts;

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

    public synchronized void failNextCreateWithConcurrentConflict() {
        this.nextCreateConcurrentConflicts++;
    }

    public synchronized void failNextCancelWithConcurrentConflict() {
        this.nextCancelConcurrentConflicts++;
    }

    public synchronized void failNextExpireWithConcurrentConflict() {
        this.nextExpireConcurrentConflicts++;
    }

    public synchronized void failNextApplyRideStartedWithHoldStateConflict(int times) {
        if (times < 0) {
            throw new IllegalArgumentException("times must be >= 0");
        }
        this.nextApplyRideStartedHoldStateConflicts = times;
    }

    public synchronized void seedReservation(Reservation reservation, boolean withHolds) {
        Reservation truncated = truncateReservation(reservation);
        reservations.put(truncated.reservationId(), truncated);
        if (withHolds && truncated instanceof ActiveReservation active) {
            vehicleHolds.put(
                    active.vehicleId(),
                    new ActiveHold(
                            active.vehicleId(), active.reservationId(), active.userId(), active.expiresAt()));
            userHolds.put(
                    active.userId(),
                    new UserHold(active.userId(), active.reservationId(), active.vehicleId(), active.expiresAt()));
        }
    }

    public synchronized void seedVehicleHold(ActiveHold hold) {
        vehicleHolds.put(
                hold.vehicleId(),
                new ActiveHold(
                        hold.vehicleId(), hold.reservationId(), hold.userId(), ms(hold.expiresAt())));
    }

    public synchronized void seedUserHold(UserHold hold) {
        userHolds.put(
                hold.userId(),
                new UserHold(hold.userId(), hold.reservationId(), hold.vehicleId(), ms(hold.expiresAt())));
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
        ActiveHold hold = vehicleHolds.get(vehicleId);
        return hold == null ? new EmptyHold(vehicleId) : hold;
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
    public synchronized ListOutcome list(ReservationFilter filter, PageRequest page, Instant now) {
        int offset = 0;
        if (page.cursor().isPresent()) {
            try {
                offset = Integer.parseInt(page.cursor().get());
                if (offset < 0) {
                    return new ListOutcome.InvalidCursor();
                }
            } catch (NumberFormatException e) {
                return new ListOutcome.InvalidCursor();
            }
        }

        List<Reservation> matched = reservations.values().stream()
                .map(r -> r.projectIfExpired(now))
                .filter(r -> filter.userId().isEmpty() || r.userId().equals(filter.userId().get()))
                .filter(r -> filter.vehicleId().isEmpty() || r.vehicleId().equals(filter.vehicleId().get()))
                .filter(r -> filter.zoneId().isEmpty() || r.zoneId().equals(filter.zoneId().get()))
                .filter(r -> filter.states().isEmpty() || filter.states().contains(stateOf(r)))
                .sorted(Comparator.comparing(Reservation::reservedAt).reversed()
                        .thenComparing(r -> r.reservationId().value(), Comparator.reverseOrder()))
                .toList();

        if (offset >= matched.size()) {
            return new ListOutcome.Listed(new ListReservations.Page(List.of(), Optional.empty()));
        }
        int end = Math.min(offset + page.limit(), matched.size());
        List<Reservation> slice = matched.subList(offset, end);
        Optional<String> nextCursor = end < matched.size() ? Optional.of(String.valueOf(end)) : Optional.empty();
        return new ListOutcome.Listed(new ListReservations.Page(slice, nextCursor));
    }

    @Override
    public synchronized ExpirationCandidates.CandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken) {
        if (onEachCandidateQuery != null) {
            onEachCandidateQuery.run();
        }
        String afterKey = continuationToken.orElse("");
        List<ActiveReservation> all = reservations.values().stream()
                .filter(ActiveReservation.class::isInstance)
                .map(ActiveReservation.class::cast)
                .filter(a -> !quarantinedHolds.contains(a.reservationId()))
                .filter(a -> !upToInclusive.isBefore(a.expiresAt()))
                .filter(a -> afterKey.isEmpty() || expirationSortKey(a).compareTo(afterKey) > 0)
                .sorted(Comparator.comparing(InMemoryReservationsStore::expirationSortKey))
                .toList();

        if (all.isEmpty()) {
            return new ExpirationCandidates.CandidatePage(List.of(), Optional.empty());
        }
        int end = Math.min(pageLimit, all.size());
        List<ActiveReservation> slice = all.subList(0, end);
        Optional<String> next = end < all.size()
                ? Optional.of(expirationSortKey(slice.get(slice.size() - 1)))
                : Optional.empty();
        return new ExpirationCandidates.CandidatePage(slice, next);
    }

    private static String expirationSortKey(ActiveReservation active) {
        return active.expiresAt().toString() + "#" + active.reservationId().value();
    }

    @Override
    public synchronized CreateOutcome create(
            ActiveReservation reservation,
            UUID idempotencyKey,
            IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now) {
        if (beforeNextCreate != null) {
            Runnable hook = beforeNextCreate;
            beforeNextCreate = null;
            hook.run();
        }
        if (nextCreateConcurrentConflicts > 0) {
            nextCreateConcurrentConflicts--;
            return new CreateOutcome.ConcurrentConflict();
        }
        ActiveReservation stored = (ActiveReservation) truncateReservation(reservation);
        // Orden de prioridad §1.5: 4 (IDEMPOTENCY) -> 3 (VEHICLE#RIDE) -> 1 (VEHICLE#HOLD) -> 2 (USER#HOLD)
        if (idempotency.containsKey(idempotencyKey)) {
            return new CreateOutcome.IdempotencyKeyConflict();
        }
        ActiveRideMarker activeRide = activeRides.get(stored.vehicleId());
        if (activeRide != null && !(activeRide.expiresAt().getEpochSecond() < now.getEpochSecond())) {
            return new CreateOutcome.VehicleInUseConflict();
        }
        if (vehicleHolds.containsKey(stored.vehicleId())) {
            return new CreateOutcome.VehicleHoldConflict();
        }
        if (userHolds.containsKey(stored.userId())) {
            return new CreateOutcome.UserHoldConflict();
        }
        if (reservations.containsKey(stored.reservationId())) {
            throw new IllegalStateException("Duplicate reservationId: " + stored.reservationId().value());
        }

        reservations.put(stored.reservationId(), stored);
        vehicleHolds.put(
                stored.vehicleId(),
                new ActiveHold(
                        stored.vehicleId(),
                        stored.reservationId(),
                        stored.userId(),
                        stored.expiresAt()));
        userHolds.put(
                stored.userId(),
                new UserHold(
                        stored.userId(),
                        stored.reservationId(),
                        stored.vehicleId(),
                        stored.expiresAt()));
        idempotency.put(idempotencyKey, idempotencyRecord);
        outbox.addAll(events);
        return new CreateOutcome.Created();
    }

    @Override
    public synchronized CancelOutcome cancel(
            CancelledReservation cancelled,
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
        if (nextCancelConcurrentConflicts > 0) {
            nextCancelConcurrentConflicts--;
            return new CancelOutcome.ConcurrentConflict();
        }
        // Orden de prioridad §1.5: 3 (IDEMPOTENCY) -> 0/1/2 (StateOrVersionConflict)
        if (idempotency.containsKey(idempotencyKey)) {
            return new CancelOutcome.IdempotencyKeyConflict();
        }
        Reservation existing = reservations.get(cancelled.reservationId());
        if (!(existing instanceof ActiveReservation active)
                || active.version() != expectedVersion
                || !active.expiresAt().isAfter(ms(now))) {
            return new CancelOutcome.StateOrVersionConflict();
        }
        ActiveHold vehHold = vehicleHolds.get(cancelled.vehicleId());
        if (vehHold != null && !vehHold.reservationId().equals(cancelled.reservationId())) {
            return new CancelOutcome.StateOrVersionConflict();
        }
        UserHold usrHold = userHolds.get(cancelled.userId());
        if (usrHold != null && !usrHold.reservationId().equals(cancelled.reservationId())) {
            return new CancelOutcome.StateOrVersionConflict();
        }

        reservations.put(cancelled.reservationId(), truncateReservation(cancelled));
        vehicleHolds.remove(cancelled.vehicleId());
        userHolds.remove(cancelled.userId());
        idempotency.put(idempotencyKey, idempotencyRecord);
        outbox.addAll(events);
        return new CancelOutcome.Cancelled();
    }

    @Override
    public synchronized ExpireOutcome expire(
            ExpiredReservation expired,
            long expectedVersion,
            List<EventDispatcher.OutgoingEvent> events) {
        if (onEachExpire != null) {
            onEachExpire.run();
        }
        if (nextExpireConcurrentConflicts > 0) {
            nextExpireConcurrentConflicts--;
            return new ExpireOutcome.ConcurrentConflict();
        }
        Reservation existing = reservations.get(expired.reservationId());
        if (!(existing instanceof ActiveReservation active) || active.version() != expectedVersion) {
            return new ExpireOutcome.AlreadyClosedOrModified();
        }
        ActiveHold vehHold = vehicleHolds.get(expired.vehicleId());
        if (vehHold != null && !vehHold.reservationId().equals(expired.reservationId())) {
            return new ExpireOutcome.BrokenHoldInvariant();
        }
        UserHold usrHold = userHolds.get(expired.userId());
        if (usrHold != null && !usrHold.reservationId().equals(expired.reservationId())) {
            return new ExpireOutcome.BrokenHoldInvariant();
        }

        reservations.put(expired.reservationId(), truncateReservation(expired));
        vehicleHolds.remove(expired.vehicleId());
        userHolds.remove(expired.userId());
        outbox.addAll(events);
        return new ExpireOutcome.Expired();
    }

    @Override
    public synchronized void quarantineBrokenHold(ActiveReservation reservation) {
        if (onEachQuarantine != null) {
            onEachQuarantine.run();
        }
        Reservation existing = reservations.get(reservation.reservationId());
        if (existing instanceof ActiveReservation active && active.version() == reservation.version()) {
            quarantinedHolds.add(reservation.reservationId());
        }
    }

    @Override
    public synchronized RideEventWriter.RideStartedOutcome applyRideStarted(RideStartedPlan plan) {
        if (beforeNextApplyRideStarted != null) {
            Runnable hook = beforeNextApplyRideStarted;
            beforeNextApplyRideStarted = null;
            hook.run();
        }
        if (nextApplyRideStartedHoldStateConflicts > 0) {
            nextApplyRideStartedHoldStateConflicts--;
            return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
        }
        // 1. Índice 0: PROCESSED#
        if (processed.contains(plan.eventId())) {
            return new RideEventWriter.RideStartedOutcome.Duplicate();
        }
        // 2. R2: VEHICLE#RIDE + ConditionCheck RIDE_ENDED#
        if (plan.activeRideWrite().isPresent()) {
            RideStartedPlan.ActiveRideWrite write = plan.activeRideWrite().get();
            if (endedRides.containsKey(write.rideId())) {
                return new RideEventWriter.RideStartedOutcome.ActiveRideMarkerConflict();
            }
            ActiveRideMarker current = activeRides.get(write.vehicleId());
            if (current != null && !current.startedAt().isBefore(write.startedAt())) {
                return new RideEventWriter.RideStartedOutcome.ActiveRideMarkerConflict();
            }
        }
        // 3. Guarda A1 sobre VEHICLE#HOLD
        if (plan.guardVehicleHoldAbsent().isPresent()
                && vehicleHolds.containsKey(plan.guardVehicleHoldAbsent().get())) {
            return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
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
            if (!(current instanceof ActiveReservation active) || active.version() != expectedVersion) {
                return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
            }
            ActiveHold vehHold = vehicleHolds.get(target.vehicleId());
            if (vehHold != null && !vehHold.reservationId().equals(target.reservationId())) {
                return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
            }
            UserHold usrHold = userHolds.get(target.userId());
            if (usrHold != null && !usrHold.reservationId().equals(target.reservationId())) {
                return new RideEventWriter.RideStartedOutcome.HoldStateConflict();
            }
        }

        // Commit atómico
        processed.add(plan.eventId());
        if (plan.activeRideWrite().isPresent()) {
            RideStartedPlan.ActiveRideWrite w = plan.activeRideWrite().get();
            activeRides.put(
                    w.vehicleId(),
                    new ActiveRideMarker(
                            w.vehicleId(),
                            w.rideId(),
                            w.userId(),
                            ms(w.startedAt()),
                            Instant.ofEpochSecond(w.markerExpiresAt().getEpochSecond())));
        }
        for (RideStartedEffect effect : plan.effects()) {
            switch (effect) {
                case RideStartedEffect.ConvertReservation c -> {
                    reservations.put(c.converted().reservationId(), truncateReservation(c.converted()));
                    vehicleHolds.remove(c.converted().vehicleId());
                    userHolds.remove(c.converted().userId());
                }
                case RideStartedEffect.CompensateReservation c -> {
                    reservations.put(c.cancelled().reservationId(), truncateReservation(c.cancelled()));
                    vehicleHolds.remove(c.cancelled().vehicleId());
                    userHolds.remove(c.cancelled().userId());
                    outbox.add(c.event());
                }
                case RideStartedEffect.ExpireReservation e -> {
                    reservations.put(e.expired().reservationId(), truncateReservation(e.expired()));
                    vehicleHolds.remove(e.expired().vehicleId());
                    userHolds.remove(e.expired().userId());
                    outbox.add(e.event());
                }
            }
        }
        return new RideEventWriter.RideStartedOutcome.Applied();
    }

    @Override
    public synchronized RideEventWriter.RideFinishedOutcome applyRideFinished(
            UUID eventId,
            RideId rideId,
            VehicleId vehicleId,
            Instant finishedAt,
            Instant processedAt) {
        if (processed.contains(eventId)) {
            return new RideEventWriter.RideFinishedOutcome.Duplicate();
        }
        processed.add(eventId);
        endedRides.put(rideId, new EndedRideTombstone(rideId, vehicleId, ms(finishedAt)));
        ActiveRideMarker current = activeRides.get(vehicleId);
        if (current != null && !current.rideId().equals(rideId)) {
            return new RideEventWriter.RideFinishedOutcome.MarkerOwnedByOtherRide();
        }
        activeRides.remove(vehicleId);
        return new RideEventWriter.RideFinishedOutcome.MarkerReleasedOrAbsent();
    }

    private static Instant ms(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS);
    }

    private static Reservation truncateReservation(Reservation reservation) {
        ReservationDetails details = truncateDetails(reservation.details());
        return switch (reservation) {
            case ActiveReservation a -> new ActiveReservation(details, a.version());
            case CancelledReservation c ->
                    new CancelledReservation(details, c.version(), ms(c.cancelledAt()), c.cancellationReason());
            case ExpiredReservation e -> new ExpiredReservation(details, e.version(), ms(e.expiredAt()));
            case ConvertedReservation v ->
                    new ConvertedReservation(details, v.version(), ms(v.convertedAt()), v.rideId());
        };
    }

    private static ReservationDetails truncateDetails(ReservationDetails details) {
        return new ReservationDetails(
                details.reservationId(),
                details.vehicleId(),
                details.vehicleType(),
                details.userId(),
                details.zoneId(),
                new ReservationWindow(ms(details.window().reservedAt()), ms(details.window().expiresAt())),
                details.originCorrelationId());
    }

    private static ReservationFilter.State stateOf(Reservation reservation) {
        return switch (reservation) {
            case ActiveReservation _ -> ReservationFilter.State.ACTIVE;
            case CancelledReservation _ -> ReservationFilter.State.CANCELLED;
            case ExpiredReservation _ -> ReservationFilter.State.EXPIRED;
            case ConvertedReservation _ -> ReservationFilter.State.CONVERTED;
        };
    }
}
