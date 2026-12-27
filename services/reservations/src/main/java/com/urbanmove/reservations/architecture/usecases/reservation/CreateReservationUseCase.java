package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleState;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleType;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: crear una reserva de 15 min con idempotencia, pre-expiración en línea y anti-doble reserva. */
public final class CreateReservationUseCase implements CreateReservation {

    public static final String OPERATION = "CREATE_RESERVATION";

    private final ReservationReader reservationReader;
    private final ReservationWriter reservationWriter;
    private final IdempotencyStore idempotencyStore;
    private final AvailabilityCatalog availabilityCatalog;
    private final EventDispatcher eventDispatcher;
    private final Supplier<ReservationId> reservationIdGenerator;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;
    private final Duration reservationTtl;

    public CreateReservationUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            IdempotencyStore idempotencyStore,
            AvailabilityCatalog availabilityCatalog,
            EventDispatcher eventDispatcher,
            Supplier<ReservationId> reservationIdGenerator,
            Supplier<UUID> eventIdGenerator,
            Clock clock,
            Duration reservationTtl) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
        this.availabilityCatalog = Objects.requireNonNull(availabilityCatalog, "availabilityCatalog");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.reservationIdGenerator = Objects.requireNonNull(reservationIdGenerator, "reservationIdGenerator");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.reservationTtl = Objects.requireNonNull(reservationTtl, "reservationTtl");
        if (reservationTtl.isNegative() || reservationTtl.isZero()) {
            throw new IllegalArgumentException("reservationTtl must be positive");
        }
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human && human.hasRole(Role.USER))) {
            return new Result.Forbidden();
        }
        UserId userId = human.userId();
        String fingerprint = fingerprint(userId, command.vehicleId().value());

        // 1. Comprobación previa y consistente de IDEMPOTENCY# (antes de cualquier lectura externa)
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveExistingIdempotency(existing, fingerprint);
        }

        // 2. Pre-expiración en línea de candados vencidos (TX-EXP separadas)
        Instant preCheckNow = clock.instant();
        Optional<ReservationId> expiredVehicleResId = Optional.empty();
        if (reservationReader.findVehicleHold(command.vehicleId()) instanceof VehicleHold.Active vehHold
                && vehHold.isExpiredAt(preCheckNow)) {
            expireInlineIfActiveAndExpired(vehHold.reservationId(), preCheckNow);
            expiredVehicleResId = Optional.of(vehHold.reservationId());
        }
        if (reservationReader.findUserHold(userId)
                instanceof Lookup.Found<ReservationReader.UserHold>(var usrHold)
                && !expiredVehicleResId.map(usrHold.reservationId()::equals).orElse(false)
                && !preCheckNow.isBefore(usrHold.expiresAt())) {
            expireInlineIfActiveAndExpired(usrHold.reservationId(), preCheckNow);
        }

        // 3. Consulta síncrona a availability (exige estrictamente AVAILABLE)
        VehicleType vehicleType;
        ZoneId zoneId;
        switch (availabilityCatalog.checkVehicle(command.vehicleId())) {
            case AvailabilityCatalog.VehicleCheckResult.Available(VehicleType vt, ZoneId z) -> {
                vehicleType = vt;
                zoneId = z;
            }
            case AvailabilityCatalog.VehicleCheckResult.NotFound ignored -> {
                return new Result.VehicleNotFound(command.vehicleId());
            }
            case AvailabilityCatalog.VehicleCheckResult.Unavailable ignored -> {
                return new Result.DependencyUnavailable();
            }
            case AvailabilityCatalog.VehicleCheckResult.NotAvailable(VehicleState currentState) -> {
                return new Result.VehicleNotAvailable(command.vehicleId(), Optional.of(currentState));
            }
        }

        // 4. TX-CREATE con un único reintento acotado si el HOLD desapareció o venció (B3)
        ReservationId reservationId = reservationIdGenerator.get();
        IdempotencyStore.IdempotencyRecord idempotencyRecord =
                new IdempotencyStore.IdempotencyRecord(OPERATION, fingerprint, reservationId);

        for (int attempt = 0; attempt < 2; attempt++) {
            boolean canRetry = attempt == 0;
            Instant now = clock.instant();
            Reservation.Created created = Reservation.create(
                    reservationId,
                    command.vehicleId(),
                    vehicleType,
                    userId,
                    zoneId,
                    now,
                    reservationTtl,
                    command.correlationId());
            List<EventDispatcher.OutgoingEvent> outgoing = created.events().stream()
                    .map(event -> new EventDispatcher.OutgoingEvent(
                            eventIdGenerator.get(), command.correlationId(), event))
                    .toList();

            switch (reservationWriter.create(
                    created.reservation(), command.idempotencyKey(), idempotencyRecord, outgoing, now)) {
                case ReservationWriter.CreateOutcome.Created ignored -> {
                    eventDispatcher.dispatch(outgoing);
                    return new Result.Created(created.reservation());
                }
                case ReservationWriter.CreateOutcome.IdempotencyKeyConflict ignored -> {
                    return resolveIdempotencyConflict(command.idempotencyKey(), fingerprint);
                }
                case ReservationWriter.CreateOutcome.VehicleInUseConflict ignored -> {
                    return new Result.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.IN_USE));
                }
                case ReservationWriter.CreateOutcome.VehicleHoldConflict ignored -> {
                    Instant retryNow = clock.instant();
                    VehicleHold currentHold = reservationReader.findVehicleHold(command.vehicleId());
                    if (currentHold instanceof VehicleHold.Empty) {
                        if (canRetry) {
                            continue;
                        }
                        return new Result.ConcurrentConflict();
                    }
                    if (currentHold instanceof VehicleHold.Active activeHold && activeHold.isExpiredAt(retryNow)) {
                        expireInlineIfActiveAndExpired(activeHold.reservationId(), retryNow);
                        if (canRetry) {
                            continue;
                        }
                        return new Result.ConcurrentConflict();
                    }
                    return new Result.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.RESERVED));
                }
                case ReservationWriter.CreateOutcome.UserHoldConflict ignored -> {
                    Instant retryNow = clock.instant();
                    Lookup<ReservationReader.UserHold> currentHold = reservationReader.findUserHold(userId);
                    if (currentHold instanceof Lookup.NotFound<?>) {
                        if (canRetry) {
                            continue;
                        }
                        return new Result.ConcurrentConflict();
                    }
                    if (currentHold instanceof Lookup.Found<ReservationReader.UserHold>(var activeUserHold)) {
                        if (!retryNow.isBefore(activeUserHold.expiresAt())) {
                            expireInlineIfActiveAndExpired(activeUserHold.reservationId(), retryNow);
                            if (canRetry) {
                                continue;
                            }
                            return new Result.ConcurrentConflict();
                        }
                        return new Result.ActiveReservationExists(
                                userId, Optional.of(activeUserHold.reservationId()));
                    }
                    return new Result.ConcurrentConflict();
                }
                case ReservationWriter.CreateOutcome.ConcurrentConflict ignored -> {
                    return resolveConcurrentConflictAfterRetries(command, userId, fingerprint);
                }
            }
        }
        return new Result.ConcurrentConflict();
    }

    private Result resolveConcurrentConflictAfterRetries(Command command, UserId userId, String fingerprint) {
        // Prioridad §1.5 / §4: relectura consistente de IDEMPOTENCY#, VEHICLE#RIDE, VEHICLE#HOLD y USER#HOLD
        // antes de devolver 409 concurrent-update (asegura 200 en Carrera 4 y vehicle-not-available en Carrera 1).
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveExistingIdempotency(existing, fingerprint);
        }

        Instant recheckNow = clock.instant();
        if (reservationReader.findActiveRide(command.vehicleId())
                        instanceof Lookup.Found<ReservationReader.ActiveRideMarker>(var activeRide)
                && !(activeRide.expiresAt().getEpochSecond() < recheckNow.getEpochSecond())) {
            return new Result.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.IN_USE));
        }

        if (reservationReader.findVehicleHold(command.vehicleId()) instanceof VehicleHold.Active activeVehHold) {
            if (activeVehHold.isExpiredAt(recheckNow)) {
                expireInlineIfActiveAndExpired(activeVehHold.reservationId(), recheckNow);
            } else {
                return new Result.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.RESERVED));
            }
        }

        if (reservationReader.findUserHold(userId)
                instanceof Lookup.Found<ReservationReader.UserHold>(var activeUserHold)) {
            if (!recheckNow.isBefore(activeUserHold.expiresAt())) {
                expireInlineIfActiveAndExpired(activeUserHold.reservationId(), recheckNow);
            } else {
                return new Result.ActiveReservationExists(userId, Optional.of(activeUserHold.reservationId()));
            }
        }

        return new Result.ConcurrentConflict();
    }

    private void expireInlineIfActiveAndExpired(ReservationId reservationId, Instant now) {
        if (!(reservationReader.findById(reservationId)
                instanceof Lookup.Found<Reservation>(Reservation.Active active))) {
            return;
        }
        if (!active.isExpiredAt(now)) {
            return;
        }
        if (active.expire(now)
                instanceof TransitionResult.Transitioned<
                        Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var transitioned)) {
            List<EventDispatcher.OutgoingEvent> outgoing = transitioned.events().stream()
                    .map(event -> new EventDispatcher.OutgoingEvent(
                            eventIdGenerator.get(), active.originCorrelationId(), event))
                    .toList();
            if (reservationWriter.expire(transitioned.reservation(), active.version(), outgoing)
                    instanceof ReservationWriter.ExpireOutcome.Expired) {
                eventDispatcher.dispatch(outgoing);
            }
        }
    }

    private Result resolveIdempotencyConflict(UUID idempotencyKey, String expectedFingerprint) {
        return switch (idempotencyStore.find(idempotencyKey)) {
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing) ->
                    resolveExistingIdempotency(existing, expectedFingerprint);
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> ignored ->
                    new Result.IdempotencyKeyReused();
        };
    }

    private Result resolveExistingIdempotency(
            IdempotencyStore.IdempotencyRecord existing, String expectedFingerprint) {
        if (!OPERATION.equals(existing.operation()) || !expectedFingerprint.equals(existing.fingerprint())) {
            return new Result.IdempotencyKeyReused();
        }
        return switch (reservationReader.findById(existing.resourceId())) {
            case Lookup.Found<Reservation>(Reservation reservation) ->
                    new Result.Replayed(reservation.projectIfExpired(clock.instant()));
            case Lookup.NotFound<Reservation> ignored ->
                    throw new IllegalStateException(
                            "Idempotency record references missing reservation: "
                                    + existing.resourceId().value());
        };
    }

    private static String fingerprint(UserId userId, String vehicleId) {
        return userId.value() + ":" + vehicleId;
    }
}
