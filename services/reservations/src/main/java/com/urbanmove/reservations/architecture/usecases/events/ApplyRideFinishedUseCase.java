package com.urbanmove.reservations.architecture.usecases.events;

import com.urbanmove.reservations.architecture.ports.in.events.ApplyRideFinished;
import com.urbanmove.reservations.architecture.ports.out.persistence.ProcessedEvents;
import com.urbanmove.reservations.architecture.ports.out.persistence.ride.RideEventWriter;
import java.time.Clock;
import java.util.Objects;

/** Caso de uso: consumir `RideFinished` de forma idempotente escribiendo lápida y limpiando marcador activo. */
public final class ApplyRideFinishedUseCase implements ApplyRideFinished {

    private final RideEventWriter writer;
    private final ProcessedEvents processedEvents;
    private final Clock clock;

    public ApplyRideFinishedUseCase(RideEventWriter writer, ProcessedEvents processedEvents, Clock clock) {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.processedEvents = Objects.requireNonNull(processedEvents, "processedEvents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        return processedEvents.exists(command.eventId()) ? new Result.Duplicate() : apply(command);
    }

    private Result apply(Command command) {
        return switch (writer.applyRideFinished(
                command.eventId(), command.rideId(), command.vehicleId(), command.finishedAt(), clock.instant())) {
            case RideEventWriter.RideFinishedOutcome.MarkerReleasedOrAbsent _ -> new Result.MarkerReleasedOrAbsent();
            case RideEventWriter.RideFinishedOutcome.MarkerOwnedByOtherRide _ -> new Result.MarkerOwnedByOtherRide();
            case RideEventWriter.RideFinishedOutcome.Duplicate _ -> new Result.Duplicate();
        };
    }
}
