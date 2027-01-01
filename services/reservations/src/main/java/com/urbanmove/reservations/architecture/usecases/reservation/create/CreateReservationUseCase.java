package com.urbanmove.reservations.architecture.usecases.reservation.create;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.ports.in.reservation.CreateReservation;
import com.urbanmove.reservations.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import com.urbanmove.reservations.architecture.ports.out.persistence.expiration.ExpirationWriter;
import com.urbanmove.reservations.architecture.usecases.IdempotencyCheck;
import com.urbanmove.reservations.architecture.usecases.IdempotentRequest;
import com.urbanmove.reservations.architecture.usecases.reservation.InlineExpiration;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: crear una reserva de 15 min con idempotencia, pre-expiración en línea y anti-doble reserva. */
public final class CreateReservationUseCase implements CreateReservation {

    public static final String OPERATION = "CREATE_RESERVATION";

    private final HeldLocks locks;
    private final CreationReplay replay;
    private final VehicleCheck vehicleCheck;
    private final ReservationRecorder recorder;
    private final Supplier<ReservationId> reservationIds;
    private final Clock clock;

    public CreateReservationUseCase(
            ReservationReader reader,
            ReservationWriter writer,
            ExpirationWriter expirationWriter,
            IdempotencyStore idempotencyStore,
            AvailabilityCatalog availability,
            EventDispatcher events,
            Supplier<ReservationId> reservationIds,
            Supplier<UUID> eventIds,
            Clock clock,
            Duration reservationTtl) {
        this.locks = new HeldLocks(
                Objects.requireNonNull(reader, "reader"),
                new InlineExpiration(
                        reader,
                        Objects.requireNonNull(expirationWriter, "expirationWriter"),
                        Objects.requireNonNull(events, "events"),
                        Objects.requireNonNull(eventIds, "eventIds")));
        this.replay = new CreationReplay(new IdempotencyCheck(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"),
                reader,
                Objects.requireNonNull(clock, "clock")));
        this.recorder = new ReservationRecorder(
                replay,
                locks,
                Objects.requireNonNull(writer, "writer"),
                events,
                eventIds,
                clock,
                requirePositive(Objects.requireNonNull(reservationTtl, "reservationTtl")));
        this.vehicleCheck = new VehicleCheck(Objects.requireNonNull(availability, "availability"));
        this.reservationIds = Objects.requireNonNull(reservationIds, "reservationIds");
        this.clock = clock;
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human && human.hasRole(Role.USER))) {
            return new Result.Forbidden();
        }
        IdempotentRequest request = IdempotentRequest.of(
                command.idempotencyKey(), OPERATION, human.userId().value(), command.vehicleId().value());
        // La clave se lee antes de llamar a availability.
        return replay.of(request).orElseGet(() -> createNew(human.userId(), command, request));
    }

    private Result createNew(UserId userId, Command command, IdempotentRequest request) {
        locks.expireDue(command.vehicleId(), userId, clock.instant());
        return switch (vehicleCheck.check(command.vehicleId())) {
            case VehicleCheck.Refused(var result) -> result;
            case VehicleCheck.Passed(var vehicleType, var zoneId) -> {
                ReservationId reservationId = reservationIds.get();
                yield recorder.record(
                        new ReservationDraft(
                                reservationId, command.vehicleId(), vehicleType, userId, zoneId, command.correlationId()),
                        request);
            }
        };
    }

    private static Duration requirePositive(Duration reservationTtl) {
        if (reservationTtl.isNegative() || reservationTtl.isZero()) {
            throw new IllegalArgumentException("reservationTtl must be positive");
        }
        return reservationTtl;
    }
}
