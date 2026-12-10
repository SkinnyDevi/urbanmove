package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationWriter;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: consumir `RideFinished` de forma idempotente escribiendo lápida y limpiando marcador activo. */
public final class ApplyRideFinishedUseCase implements ApplyRideFinished {

    private final ReservationWriter reservationWriter;
    private final ProcessedEvents processedEvents;
    private final Clock clock;

    public ApplyRideFinishedUseCase(
            ReservationWriter reservationWriter,
            ProcessedEvents processedEvents,
            Clock clock) {
        this.reservationWriter = Objects.requireNonNull(reservationWriter, "reservationWriter");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (processedEvents.exists(command.eventId())) {
            return new Result.Duplicate();
        }
        return switch (reservationWriter.applyRideFinished(
                command.eventId(),
                command.rideId(),
                command.vehicleId(),
                command.finishedAt(),
                clock.instant())) {
            case ReservationWriter.RideFinishedWriteOutcome.MarkerReleasedOrAbsent ignored ->
                    new Result.MarkerReleasedOrAbsent();
            case ReservationWriter.RideFinishedWriteOutcome.MarkerOwnedByOtherRide ignored ->
                    new Result.MarkerOwnedByOtherRide();
            case ReservationWriter.RideFinishedWriteOutcome.Duplicate ignored ->
                    new Result.Duplicate();
        };
    }
}
