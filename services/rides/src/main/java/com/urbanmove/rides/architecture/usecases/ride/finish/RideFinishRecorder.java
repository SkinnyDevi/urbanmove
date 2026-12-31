package com.urbanmove.rides.architecture.usecases.ride.finish;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.ports.in.ride.FinishRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.architecture.usecases.IdempotencyCheck;
import com.urbanmove.rides.architecture.usecases.IdempotentRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Guarda el viaje finalizado, publica sus eventos y explica por qué no se pudo guardar. */
final class RideFinishRecorder {

    private final IdempotencyCheck idempotency;
    private final RideReader reader;
    private final RideWriter writer;
    private final EventDispatcher events;

    RideFinishRecorder(IdempotencyStore store, RideReader reader, RideWriter writer, EventDispatcher events) {
        this.idempotency = new IdempotencyCheck(store, reader);
        this.reader = reader;
        this.writer = writer;
        this.events = events;
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    Optional<FinishRide.Outcome> replayOf(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New ignored -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(FinishedRide ride) ->
                    Optional.of(new FinishRide.Outcome.AlreadyFinished(ride));
            case IdempotencyCheck.Verdict.Repeated ignored ->
                    Optional.of(new FinishRide.Outcome.ConcurrentConflict());
            case IdempotencyCheck.Verdict.Unresolved ignored ->
                    Optional.of(new FinishRide.Outcome.ConcurrentConflict());
            case IdempotencyCheck.Verdict.KeyReused ignored ->
                    Optional.of(new FinishRide.Outcome.IdempotencyKeyReused());
        };
    }

    FinishRide.Outcome record(
            FinishedRide ride,
            long expectedVersion,
            IdempotentRequest request,
            List<EventDispatcher.OutgoingEvent> outgoing,
            Instant now) {
        var idempotencyRecord = request.recordFor(ride.rideId());
        return switch (writer.finish(ride, expectedVersion, request.key(), idempotencyRecord, outgoing, now)) {
            case RideWriter.FinishOutcome.Finished ignored -> finished(ride, outgoing);
            case RideWriter.FinishOutcome.IdempotencyKeyConflict ignored ->
                    replayOf(request).orElseGet(FinishRide.Outcome.ConcurrentConflict::new);
            case RideWriter.FinishOutcome.VersionConflict ignored -> afterConflict(ride.rideId(), request);
            case RideWriter.FinishOutcome.ConcurrentConflict ignored -> afterConflict(ride.rideId(), request);
        };
    }

    private FinishRide.Outcome finished(FinishedRide ride, List<EventDispatcher.OutgoingEvent> outgoing) {
        events.dispatch(outgoing);
        return new FinishRide.Outcome.Finished(ride);
    }

    /** Relee clave y viaje: la misma petición ya aplicada o el viaje ya cerrado por otra. */
    private FinishRide.Outcome afterConflict(RideId rideId, IdempotentRequest request) {
        return replayOf(request).orElseGet(() -> currentStateOf(rideId));
    }

    private FinishRide.Outcome currentStateOf(RideId rideId) {
        if (reader.findById(rideId) instanceof Lookup.Found<Ride>(FinishedRide ignored)) {
            return new FinishRide.Outcome.InvalidStateTransition("FINISHED");
        }
        return new FinishRide.Outcome.ConcurrentConflict();
    }
}
