package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Regla R4: compensa o expira un hold propio del usuario en otro vehículo `V1` (si no aplicó R3a, cota N2/P3 5 s). */
public final class OtherVehicleUserHoldCompensationRule implements RideStartedRule {

    public static final Duration MAX_CLOCK_SKEW = Duration.ofSeconds(5);

    private final Supplier<UUID> eventIdGenerator;

    public OtherVehicleUserHoldCompensationRule(Supplier<UUID> eventIdGenerator) {
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
    }

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        if (context.willConvertOwnVehicleHold()) {
            return;
        }
        ApplyRideStarted.Command command = context.command();
        if (!(context.userHold() instanceof Lookup.Found<ReservationReader.UserHold>(var usrHold))
                || usrHold.vehicleId().equals(command.vehicleId())) {
            return;
        }
        if (!(context.userHoldReservation()
                instanceof Lookup.Found<Reservation>(Reservation.Active active))) {
            return;
        }
        if (context.isStaleForReservation(active)) {
            accumulator.addAuditWarning(
                    "Stale RideStarted ignored for reservation created after ride finished: "
                            + active.reservationId().value());
            return;
        }
        if (active.reservedAt().isAfter(command.startedAt().plus(MAX_CLOCK_SKEW))) {
            accumulator.addAuditWarning(
                    "RideStarted ignored for user hold on another vehicle created more than 5s after ride started: "
                            + active.reservationId().value());
            return;
        }
        if (active.expiresAt().isAfter(command.startedAt())) {
            CancellationReason reason = CancellationReason.systemCompensationAnotherVehicle(command.rideId());
            Instant cancelledAt =
                    context.now().isBefore(active.reservedAt()) ? active.reservedAt() : context.now();
            if (active.compensate(reason, cancelledAt, command.startedAt())
                    instanceof TransitionResult.Transitioned<
                            Reservation.Transitioned<Reservation.Cancelled>, Reservation.Action>(var transitioned)) {
                EventDispatcher.OutgoingEvent outgoing = new EventDispatcher.OutgoingEvent(
                        eventIdGenerator.get(), command.correlationId(), transitioned.events().get(0));
                accumulator.addCompensation(new ReservationWriter.RideStartedEffect.CompensateReservation(
                        transitioned.reservation(), active.version(), outgoing));
            }
        } else {
            if (active.expire(command.startedAt())
                    instanceof TransitionResult.Transitioned<
                            Reservation.Transitioned<Reservation.Expired>, Reservation.Action>(var transitioned)) {
                EventDispatcher.OutgoingEvent outgoing = new EventDispatcher.OutgoingEvent(
                        eventIdGenerator.get(), active.originCorrelationId(), transitioned.events().get(0));
                accumulator.addExpiration(new ReservationWriter.RideStartedEffect.ExpireReservation(
                        transitioned.reservation(), active.version(), outgoing));
            }
        }
    }
}
