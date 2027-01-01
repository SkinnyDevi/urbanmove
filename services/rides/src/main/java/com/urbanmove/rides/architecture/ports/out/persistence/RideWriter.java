package com.urbanmove.rides.architecture.ports.out.persistence;

import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Puerto de escritura transaccional para iniciar y finalizar viajes junto con sus candados y outbox. */
public interface RideWriter {

    StartOutcome start(
            ActiveRide ride,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    FinishOutcome finish(
            FinishedRide ride,
            long expectedVersion,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    sealed interface StartOutcome {

        record Created() implements StartOutcome {}

        record IdempotencyKeyConflict() implements StartOutcome {}

        record VehicleRideConflict() implements StartOutcome {}

        record UserRideConflict() implements StartOutcome {}

        record ConcurrentConflict() implements StartOutcome {}
    }

    sealed interface FinishOutcome {

        record Finished() implements FinishOutcome {}

        record IdempotencyKeyConflict() implements FinishOutcome {}

        record VersionConflict() implements FinishOutcome {}

        record ConcurrentConflict() implements FinishOutcome {}
    }
}
