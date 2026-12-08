package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideStarted;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: consumir `RideStarted` componiendo las reglas R1–R5 y guarda A1 en una única transacción. */
public final class ApplyRideStartedUseCase implements ApplyRideStarted {

    public static final Duration STALE_HORIZON = Duration.ofDays(7);
    public static final int MAX_ATTEMPTS = 6;
    private static final String EVENT_TYPE = "RideStarted";

    private final ReservationReader reservationReader;
    private final ReservationWriter reservationWriter;
    private final ProcessedEvents processedEvents;
    private final EventDispatcher eventDispatcher;
    private final List<RideStartedRule> rules;
    private final Clock clock;

    public ApplyRideStartedUseCase(
            ReservationReader reservationReader,
            ReservationWriter reservationWriter,
            ProcessedEvents processedEvents,
            EventDispatcher eventDispatcher,
            List<RideStartedRule> rules,
            Clock clock) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (processedEvents.exists(command.eventId())) {
            return new Result.Duplicate();
        }

        Instant initialNow = clock.instant();
        if (initialNow.minus(STALE_HORIZON).isAfter(command.startedAt())) {
            return switch (processedEvents.markProcessed(command.eventId(), EVENT_TYPE, initialNow)) {
                case MARKED -> new Result.StaleIgnored("Stale RideStarted older than 7d horizon ignored");
                case DUPLICATE -> new Result.Duplicate();
            };
        }

        boolean includeActiveRideMarker = true;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Instant now = clock.instant();
            RideStartedContext context = loadContext(command, now, includeActiveRideMarker);
            RideStartedPlanAccumulator accumulator = new RideStartedPlanAccumulator();
            for (RideStartedRule rule : rules) {
                rule.evaluate(context, accumulator);
            }

            // Guarda A1: serializa frente a createReservation concurrente cuando vehicleHold está ausente.
            // No se añade guarda sobre USER#HOLD (N2).
            Optional<VehicleId> guardVehicleHoldAbsent =
                    !context.isEventObsoleteForGuard() && context.vehicleHold() instanceof VehicleHold.Empty
                            ? Optional.of(command.vehicleId())
                            : Optional.empty();

            ReservationWriter.RideStartedPlan plan =
                    accumulator.buildPlan(command.eventId(), now, guardVehicleHoldAbsent);

            switch (reservationWriter.applyRideStarted(plan)) {
                case ReservationWriter.RideStartedWriteOutcome.Applied ignored -> {
                    List<EventDispatcher.OutgoingEvent> outgoing = accumulator.outgoingEvents();
                    if (!outgoing.isEmpty()) {
                        eventDispatcher.dispatch(outgoing);
                    }
                    return new Result.Applied(accumulator.buildSummary());
                }
                case ReservationWriter.RideStartedWriteOutcome.Duplicate ignored -> {
                    return new Result.Duplicate();
                }
                case ReservationWriter.RideStartedWriteOutcome.ActiveRideMarkerConflict ignored -> {
                    includeActiveRideMarker = false;
                }
                case ReservationWriter.RideStartedWriteOutcome.HoldStateConflict ignored -> {
                    // Relectura consistente y reintento acotado (la transacción es todo-o-nada).
                }
            }
        }

        throw new IllegalStateException(
                "Exceeded maximum retries applying RideStarted event " + command.eventId());
    }

    private RideStartedContext loadContext(
            Command command, Instant now, boolean includeActiveRideMarker) {
        Lookup<ReservationReader.EndedRideTombstone> endedRide =
                reservationReader.findEndedRide(command.rideId());
        Lookup<ReservationReader.ActiveRideMarker> currentActiveRide =
                reservationReader.findActiveRide(command.vehicleId());
        VehicleHold vehicleHold = reservationReader.findVehicleHold(command.vehicleId());

        ReservationId vehicleHoldResId = null;
        Lookup<Reservation> vehicleHoldReservation = new Lookup.NotFound<>();
        if (vehicleHold instanceof VehicleHold.Active activeVehHold) {
            vehicleHoldResId = activeVehHold.reservationId();
            vehicleHoldReservation = reservationReader.findById(vehicleHoldResId);
        }

        Lookup<ReservationReader.UserHold> userHold = reservationReader.findUserHold(command.userId());
        ReservationId userHoldResId = null;
        Lookup<Reservation> userHoldReservation = new Lookup.NotFound<>();
        if (userHold instanceof Lookup.Found<ReservationReader.UserHold>(var activeUserHold)) {
            userHoldResId = activeUserHold.reservationId();
            userHoldReservation = userHoldResId.equals(vehicleHoldResId)
                    ? vehicleHoldReservation
                    : reservationReader.findById(userHoldResId);
        }

        Lookup<Reservation> referencedReservation = new Lookup.NotFound<>();
        if (command.reservationId().isPresent()) {
            ReservationId refId = command.reservationId().get();
            if (refId.equals(vehicleHoldResId)) {
                referencedReservation = vehicleHoldReservation;
            } else if (refId.equals(userHoldResId)) {
                referencedReservation = userHoldReservation;
            } else {
                referencedReservation = reservationReader.findById(refId);
            }
        }

        return new RideStartedContext(
                command,
                now,
                includeActiveRideMarker,
                endedRide,
                currentActiveRide,
                vehicleHold,
                vehicleHoldReservation,
                userHold,
                userHoldReservation,
                referencedReservation);
    }
}
