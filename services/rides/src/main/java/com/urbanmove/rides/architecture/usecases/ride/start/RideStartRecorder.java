package com.urbanmove.rides.architecture.usecases.ride.start;

import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.vehicle.VehicleId;
import com.urbanmove.rides.architecture.model.vehicle.VehicleState;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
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

/** Guarda el viaje nuevo, publica sus eventos y explica por qué no se pudo guardar. */
final class RideStartRecorder {

    private final IdempotencyCheck idempotency;
    private final RideReader reader;
    private final RideWriter writer;
    private final EventDispatcher events;

    RideStartRecorder(IdempotencyStore store, RideReader reader, RideWriter writer, EventDispatcher events) {
        this.idempotency = new IdempotencyCheck(store, reader);
        this.reader = reader;
        this.writer = writer;
        this.events = events;
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    Optional<StartRide.Outcome> replayOf(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New ignored -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(var ride) ->
                    Optional.of(new StartRide.Outcome.AlreadyStarted(ride));
            case IdempotencyCheck.Verdict.Unresolved ignored ->
                    Optional.of(new StartRide.Outcome.ConcurrentConflict());
            case IdempotencyCheck.Verdict.KeyReused ignored ->
                    Optional.of(new StartRide.Outcome.IdempotencyKeyReused());
        };
    }

    StartRide.Outcome record(
            ActiveRide ride,
            IdempotentRequest request,
            List<EventDispatcher.OutgoingEvent> outgoing,
            Instant now) {
        return switch (writer.start(ride, request.key(), request.recordFor(ride.rideId()), outgoing, now)) {
            case RideWriter.StartOutcome.Created ignored -> started(ride, outgoing);
            case RideWriter.StartOutcome.IdempotencyKeyConflict ignored ->
                    replayOf(request).orElseGet(StartRide.Outcome.ConcurrentConflict::new);
            case RideWriter.StartOutcome.UserRideConflict ignored ->
                    new StartRide.Outcome.ActiveRideExists(ride.userId(), activeRideOf(ride.userId()));
            case RideWriter.StartOutcome.VehicleRideConflict ignored -> inUse(ride.vehicleId());
            case RideWriter.StartOutcome.ConcurrentConflict ignored ->
                    replayOf(request).orElseGet(() -> heldLocks(ride));
        };
    }

    private StartRide.Outcome started(ActiveRide ride, List<EventDispatcher.OutgoingEvent> outgoing) {
        events.dispatch(outgoing);
        return new StartRide.Outcome.Started(ride);
    }

    /** Relee los candados, en el orden de prioridad de la transacción, para explicar el conflicto agotado. */
    private StartRide.Outcome heldLocks(ActiveRide ride) {
        if (reader.findActiveVehicleRide(ride.vehicleId()) instanceof Lookup.Found<RideId>) {
            return inUse(ride.vehicleId());
        }
        Optional<RideId> activeUserRide = activeRideOf(ride.userId());
        if (activeUserRide.isPresent()) {
            return new StartRide.Outcome.ActiveRideExists(ride.userId(), activeUserRide);
        }
        return new StartRide.Outcome.ConcurrentConflict();
    }

    private Optional<RideId> activeRideOf(UserId userId) {
        return reader.findActiveUserRide(userId) instanceof Lookup.Found<RideId>(var rideId)
                ? Optional.of(rideId)
                : Optional.empty();
    }

    private static StartRide.Outcome inUse(VehicleId vehicleId) {
        return new StartRide.Outcome.VehicleNotAvailable(vehicleId, Optional.of(VehicleState.IN_USE));
    }
}
