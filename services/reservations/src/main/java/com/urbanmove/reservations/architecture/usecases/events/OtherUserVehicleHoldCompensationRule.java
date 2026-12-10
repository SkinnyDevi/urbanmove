package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.TransitionResult;
import com.urbanmove.reservations.architecture.model.reservation.CancellationReason;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Regla R3b: compensa (`SYSTEM_COMPENSATION`) o expira un hold ajeno en `vehicleId` según solape real (carrera 5A). */
public final class OtherUserVehicleHoldCompensationRule implements RideStartedRule {

    private final Supplier<UUID> eventIdGenerator;

    public OtherUserVehicleHoldCompensationRule(Supplier<UUID> eventIdGenerator) {
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
    }

    @Override
    public void evaluate(RideStartedContext context, RideStartedPlanAccumulator accumulator) {
        ApplyRideStarted.Command command = context.command();
        if (!(context.vehicleHold() instanceof VehicleHold.Active vh)
                || vh.userId().equals(command.userId())) {
            return;
        }
        if (!(context.vehicleHoldReservation()
                instanceof Lookup.Found<Reservation>(Reservation.Active active))) {
            return;
        }
        if (context.isStaleForReservation(active)) {
            accumulator.addAuditWarning(
                    "Stale RideStarted ignored for reservation created after ride finished: "
                            + active.reservationId().value());
            return;
        }
        if (active.expiresAt().isAfter(command.startedAt())) {
            CancellationReason reason = CancellationReason.systemCompensationVehicleTaken(command.rideId());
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
