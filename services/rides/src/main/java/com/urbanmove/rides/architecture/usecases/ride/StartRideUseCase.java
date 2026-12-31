package com.urbanmove.rides.architecture.usecases.ride;

import com.urbanmove.rides.architecture.model.ride.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.model.vehicle.VehicleType;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso `POST /rides`: comprueba idempotencia, valida reserva/apartado y disponibilidad y persiste atómicamente. */
public final class StartRideUseCase implements StartRide {

    public static final String OPERATION = "START_RIDE";

    private final IdempotencyStore idempotencyStore;
    private final RideReader reader;
    private final RideWriter writer;
    private final ReservationsCatalog reservations;
    private final AvailabilityCatalog availability;
    private final EventDispatcher events;
    private final Clock clock;
    private final Supplier<UUID> uuidGenerator;

    public StartRideUseCase(
            IdempotencyStore idempotencyStore,
            RideReader reader,
            RideWriter writer,
            ReservationsCatalog reservations,
            AvailabilityCatalog availability,
            EventDispatcher events,
            Clock clock,
            Supplier<UUID> uuidGenerator) {
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.reservations = Objects.requireNonNull(reservations, "reservations");
        this.availability = Objects.requireNonNull(availability, "availability");
        this.events = Objects.requireNonNull(events, "events");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.uuidGenerator = Objects.requireNonNull(uuidGenerator, "uuidGenerator");
    }

    @Override
    public Outcome execute(Command command) {
        UserId userId = command.caller().userId();
        String fingerprint = fingerprint(userId, command.vehicleId(), command.reservationId());

        // Paso 0: lectura consistente de Idempotency-Key ANTES de llamar a ninguna dependencia.
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }

        // Paso 1: validar reserva explícita o consultar hold consistente del vehículo.
        ReservationResolution reservationCheck = resolveReservation(userId, command.vehicleId(), command.reservationId());
        if (reservationCheck instanceof ReservationResolution.Failed(Outcome failure)) {
            return failure;
        }
        ReservationResolution.Resolved resolvedRes = (ReservationResolution.Resolved) reservationCheck;

        // Paso 2: comprobar estado operativo, tipo y zona de origen en availability.
        AvailabilityCatalog.VehicleCheckResult vehicleCheck = availability.checkVehicle(command.vehicleId());
        VehicleType vehicleType;
        ZoneId originZoneId;
        switch (vehicleCheck) {
            case AvailabilityCatalog.VehicleCheckResult.NotFound ignored -> {
                return new Outcome.VehicleNotFound(command.vehicleId());
            }
            case AvailabilityCatalog.VehicleCheckResult.Unavailable ignored -> {
                return new Outcome.DependencyUnavailable("availability");
            }
            case AvailabilityCatalog.VehicleCheckResult.NotAvailable(VehicleState currentState) -> {
                return new Outcome.VehicleNotAvailable(command.vehicleId(), Optional.of(currentState));
            }
            case AvailabilityCatalog.VehicleCheckResult.Usable(
                    VehicleState state, VehicleType type, ZoneId zoneId) -> {
                if (!resolvedRes.hasVerifiedReservation() && state != VehicleState.AVAILABLE) {
                    return new Outcome.VehicleNotAvailable(command.vehicleId(), Optional.of(state));
                }
                vehicleType = type;
                originZoneId = zoneId;
            }
        }

        // Paso 3: crear el viaje y persistir en una única transacción junto con candados, idempotencia y outbox.
        Instant now = clock.instant();
        RideId rideId = new RideId("ride-" + uuidGenerator.get());
        Ride.Started started = Ride.start(
                rideId,
                command.vehicleId(),
                vehicleType,
                userId,
                resolvedRes.reservationId(),
                originZoneId,
                now);
        List<EventDispatcher.OutgoingEvent> outgoing = wrapEvents(started.events(), command.correlationId());
        IdempotencyStore.IdempotencyRecord idempotencyRecord =
                new IdempotencyStore.IdempotencyRecord(OPERATION, fingerprint, rideId);

        RideWriter.StartOutcome writeOutcome = writer.start(
                started.ride(), command.idempotencyKey(), idempotencyRecord, outgoing, now);

        return switch (writeOutcome) {
            case RideWriter.StartOutcome.Created ignored -> {
                events.dispatch(outgoing);
                yield new Outcome.Started(started.ride());
            }
            case RideWriter.StartOutcome.IdempotencyKeyConflict ignored ->
                    resolveIdempotencyAfterConflict(command.idempotencyKey(), fingerprint);
            case RideWriter.StartOutcome.UserRideConflict ignored ->
                    new Outcome.ActiveRideExists(userId, activeRideOf(userId));
            case RideWriter.StartOutcome.VehicleRideConflict ignored ->
                    new Outcome.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.IN_USE));
            case RideWriter.StartOutcome.ConcurrentConflict ignored ->
                    resolveStateAfterConflict(command, userId, fingerprint);
        };
    }

    private ReservationResolution resolveReservation(
            UserId userId, VehicleId vehicleId, Optional<ReservationId> requestedReservationId) {
        if (requestedReservationId.isPresent()) {
            ReservationId resId = requestedReservationId.get();
            return switch (reservations.getReservation(resId)) {
                case ReservationsCatalog.ReservationLookupResult.NotFound ignored ->
                        new ReservationResolution.Failed(new Outcome.ReservationNotFound(resId));
                case ReservationsCatalog.ReservationLookupResult.Forbidden ignored ->
                        new ReservationResolution.Failed(new Outcome.ReservationForbidden(resId));
                case ReservationsCatalog.ReservationLookupResult.Unavailable ignored ->
                        new ReservationResolution.Failed(new Outcome.DependencyUnavailable("reservations"));
                case ReservationsCatalog.ReservationLookupResult.Found(
                        ReservationId foundId, UserId ownerId, VehicleId resVehicleId, String status) -> {
                    if (!ownerId.equals(userId)) {
                        yield new ReservationResolution.Failed(new Outcome.ReservationForbidden(resId));
                    }
                    if (!"ACTIVE".equals(status)) {
                        yield new ReservationResolution.Failed(new Outcome.ReservationNotActive(resId, status));
                    }
                    if (!resVehicleId.equals(vehicleId)) {
                        yield new ReservationResolution.Failed(
                                new Outcome.ReservationVehicleMismatch(resId, vehicleId));
                    }
                    yield new ReservationResolution.Resolved(Optional.of(foundId), true);
                }
            };
        }

        return switch (reservations.getVehicleHold(vehicleId)) {
            case ReservationsCatalog.VehicleHoldLookupResult.Unavailable ignored ->
                    new ReservationResolution.Failed(new Outcome.DependencyUnavailable("reservations"));
            case ReservationsCatalog.VehicleHoldLookupResult.HeldByAnother ignored ->
                    new ReservationResolution.Failed(
                            new Outcome.VehicleNotAvailable(vehicleId, Optional.of(VehicleState.RESERVED)));
            case ReservationsCatalog.VehicleHoldLookupResult.HeldByRequester(ReservationId ownReservationId) ->
                    new ReservationResolution.Resolved(Optional.of(ownReservationId), true);
            case ReservationsCatalog.VehicleHoldLookupResult.Free ignored ->
                    new ReservationResolution.Resolved(Optional.empty(), false);
        };
    }

    /** Relee clave y candados, en el orden de prioridad de la transacción, para explicar el conflicto agotado. */
    private Outcome resolveStateAfterConflict(Command command, UserId userId, String fingerprint) {
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }
        if (reader.findActiveVehicleRide(command.vehicleId()) instanceof Lookup.Found<RideId>) {
            return new Outcome.VehicleNotAvailable(command.vehicleId(), Optional.of(VehicleState.IN_USE));
        }
        Optional<RideId> activeUserRide = activeRideOf(userId);
        if (activeUserRide.isPresent()) {
            return new Outcome.ActiveRideExists(userId, activeUserRide);
        }
        return new Outcome.ConcurrentConflict();
    }

    private Optional<RideId> activeRideOf(UserId userId) {
        return reader.findActiveUserRide(userId) instanceof Lookup.Found<RideId>(var rideId)
                ? Optional.of(rideId)
                : Optional.empty();
    }

    private Outcome resolveIdempotencyAfterConflict(UUID idempotencyKey, String fingerprint) {
        if (idempotencyStore.find(idempotencyKey)
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }
        return new Outcome.ConcurrentConflict();
    }

    private Outcome resolveIdempotency(
            IdempotencyStore.IdempotencyRecord existing, String expectedFingerprint) {
        if (!OPERATION.equals(existing.operation()) || !expectedFingerprint.equals(existing.fingerprint())) {
            return new Outcome.IdempotencyKeyReused();
        }
        return switch (reader.findById(existing.resourceId())) {
            case Lookup.Found<Ride>(var ride) -> new Outcome.AlreadyStarted(ride);
            case Lookup.NotFound<Ride> ignored -> new Outcome.ConcurrentConflict();
        };
    }

    private List<EventDispatcher.OutgoingEvent> wrapEvents(
            List<DomainEvent> domainEvents, UUID correlationId) {
        return domainEvents.stream()
                .map(event -> new EventDispatcher.OutgoingEvent(uuidGenerator.get(), correlationId, event))
                .toList();
    }

    private static String fingerprint(
            UserId userId, VehicleId vehicleId, Optional<ReservationId> reservationId) {
        return userId.value() + "|" + vehicleId.value() + "|" + reservationId.map(ReservationId::value).orElse("");
    }

    private sealed interface ReservationResolution
            permits ReservationResolution.Resolved, ReservationResolution.Failed {

        record Resolved(Optional<ReservationId> reservationId, boolean hasVerifiedReservation)
                implements ReservationResolution {
        }

        record Failed(Outcome outcome) implements ReservationResolution {
        }
    }
}
