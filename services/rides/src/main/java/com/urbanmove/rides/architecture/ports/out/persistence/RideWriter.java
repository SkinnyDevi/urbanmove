package com.urbanmove.rides.architecture.ports.out.persistence;

import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Puerto de escritura transaccional para iniciar y finalizar viajes junto con sus candados y outbox. */
public interface RideWriter {

    StartOutcome start(
            Ride.Active ride,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    FinishOutcome finish(
            Ride.Finished ride,
            long expectedVersion,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events,
            Instant now);

    sealed interface StartOutcome
            permits StartOutcome.Created,
                    StartOutcome.IdempotencyKeyConflict,
                    StartOutcome.VehicleRideConflict,
                    StartOutcome.UserRideConflict,
                    StartOutcome.ConcurrentConflict {

        record Created() implements StartOutcome {
        }

        record IdempotencyKeyConflict() implements StartOutcome {
        }

        record VehicleRideConflict() implements StartOutcome {
        }

        record UserRideConflict() implements StartOutcome {
        }

        record ConcurrentConflict() implements StartOutcome {
        }
    }

    sealed interface FinishOutcome
            permits FinishOutcome.Finished,
                    FinishOutcome.IdempotencyKeyConflict,
                    FinishOutcome.VersionConflict,
                    FinishOutcome.ConcurrentConflict {

        record Finished() implements FinishOutcome {
        }

        record IdempotencyKeyConflict() implements FinishOutcome {
        }

        record VersionConflict() implements FinishOutcome {
        }

        record ConcurrentConflict() implements FinishOutcome {
        }
    }
}
