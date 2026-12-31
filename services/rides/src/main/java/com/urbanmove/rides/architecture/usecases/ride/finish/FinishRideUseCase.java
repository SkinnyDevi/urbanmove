package com.urbanmove.rides.architecture.usecases.ride.finish;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.FinishedRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.Ride;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideChange;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingRegistry;
import com.urbanmove.rides.architecture.model.ride.pricing.RidePricingStrategy;
import com.urbanmove.rides.architecture.ports.in.ride.FinishRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.architecture.ports.out.zones.ZonesCatalog;
import com.urbanmove.rides.architecture.usecases.IdempotentRequest;
import com.urbanmove.rides.architecture.usecases.OutgoingEvents;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso `POST /rides/{rideId}/finish`: valida zona, calcula duración y coste, libera candados y publica RideFinished. */
public final class FinishRideUseCase implements FinishRide {

    public static final String OPERATION = "FINISH_RIDE";

    private final RideReader reader;
    private final ZonesCatalog zones;
    private final RidePricingRegistry pricingRegistry;
    private final RideFinishRecorder recorder;
    private final Clock clock;
    private final Supplier<UUID> uuidGenerator;

    public FinishRideUseCase(
            IdempotencyStore idempotencyStore,
            RideReader reader,
            RideWriter writer,
            ZonesCatalog zones,
            RidePricingRegistry pricingRegistry,
            EventDispatcher events,
            Clock clock,
            Supplier<UUID> uuidGenerator) {
        this.recorder = new RideFinishRecorder(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"),
                Objects.requireNonNull(reader, "reader"),
                Objects.requireNonNull(writer, "writer"),
                Objects.requireNonNull(events, "events"));
        this.reader = Objects.requireNonNull(reader, "reader");
        this.zones = Objects.requireNonNull(zones, "zones");
        this.pricingRegistry = Objects.requireNonNull(pricingRegistry, "pricingRegistry");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.uuidGenerator = Objects.requireNonNull(uuidGenerator, "uuidGenerator");
    }

    @Override
    public Outcome execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human)) {
            return new Outcome.Forbidden();
        }
        IdempotentRequest request = requestOf(human.userId(), command);
        // La clave se lee antes de llamar a zones.
        return recorder.replayOf(request).orElseGet(() -> finishNew(human, command, request));
    }

    private Outcome finishNew(Caller.Human human, Command command, IdempotentRequest request) {
        return switch (reader.findById(command.rideId())) {
            case Lookup.NotFound<Ride> ignored -> new Outcome.NotFound(command.rideId());
            case Lookup.Found<Ride>(var ride) when !canFinish(human, ride) -> new Outcome.Forbidden();
            case Lookup.Found<Ride>(FinishedRide ignored) -> new Outcome.InvalidStateTransition("FINISHED");
            case Lookup.Found<Ride>(var ride) -> finishAtDestination(ride, command, request);
        };
    }

    private Outcome finishAtDestination(Ride current, Command command, IdempotentRequest request) {
        return switch (zones.checkZone(command.destinationZoneId())) {
            case ZonesCatalog.ZoneLookupResult.Exists ignored -> transition(current, command, request);
            case ZonesCatalog.ZoneLookupResult.NotFound ignored ->
                    new Outcome.InvalidDestinationZone(command.destinationZoneId());
            case ZonesCatalog.ZoneLookupResult.Unavailable ignored -> new Outcome.DependencyUnavailable("zones");
        };
    }

    private Outcome transition(Ride current, Command command, IdempotentRequest request) {
        Instant now = clock.instant();
        RidePricingStrategy pricing = pricingRegistry.forType(current.vehicleType());
        return switch (current.finish(command.destinationZoneId(), command.distanceKm(), now, pricing)) {
            case TransitionResult.Rejected<RideChange<FinishedRide>, Ride.Action> ignored ->
                    new Outcome.InvalidStateTransition("FINISHED");
            case TransitionResult.Transitioned<RideChange<FinishedRide>, Ride.Action>(var change) -> {
                var outgoing = OutgoingEvents.wrap(change.events(), command.correlationId(), uuidGenerator);
                yield recorder.record(change.ride(), current.version(), request, outgoing, now);
            }
        };
    }

    private static boolean canFinish(Caller.Human caller, Ride ride) {
        return caller.hasRole(Role.ADMIN) || caller.userId().equals(ride.userId());
    }

    private static IdempotentRequest requestOf(UserId userId, Command command) {
        String distance = command.distanceKm()
                .map(d -> d.value().stripTrailingZeros().toPlainString())
                .orElse("");
        return IdempotentRequest.of(
                command.idempotencyKey(),
                OPERATION,
                userId.value(),
                command.rideId().value(),
                command.destinationZoneId().value(),
                distance);
    }
}
