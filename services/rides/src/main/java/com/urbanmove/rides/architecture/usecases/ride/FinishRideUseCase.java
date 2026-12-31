package com.urbanmove.rides.architecture.usecases.ride;

import com.urbanmove.rides.architecture.model.TransitionResult;
import com.urbanmove.rides.architecture.model.access.Caller;
import com.urbanmove.rides.architecture.model.access.Role;
import com.urbanmove.rides.architecture.model.ride.DistanceKm;
import com.urbanmove.rides.architecture.model.ride.DomainEvent;
import com.urbanmove.rides.architecture.model.ride.Ride;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.RidePricingRegistry;
import com.urbanmove.rides.architecture.model.ride.RidePricingStrategy;
import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.ports.in.ride.FinishRide;
import com.urbanmove.rides.architecture.ports.out.Lookup;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.architecture.ports.out.zones.ZonesCatalog;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso `POST /rides/{rideId}/finish`: valida zona, calcula duración y coste, libera candados y publica RideFinished. */
public final class FinishRideUseCase implements FinishRide {

    public static final String OPERATION = "FINISH_RIDE";

    private final IdempotencyStore idempotencyStore;
    private final RideReader reader;
    private final RideWriter writer;
    private final ZonesCatalog zones;
    private final RidePricingRegistry pricingRegistry;
    private final EventDispatcher events;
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
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.zones = Objects.requireNonNull(zones, "zones");
        this.pricingRegistry = Objects.requireNonNull(pricingRegistry, "pricingRegistry");
        this.events = Objects.requireNonNull(events, "events");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.uuidGenerator = Objects.requireNonNull(uuidGenerator, "uuidGenerator");
    }

    @Override
    public Outcome execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human)) {
            return new Outcome.Forbidden();
        }
        String fingerprint = fingerprint(
                human, command.rideId(), command.destinationZoneId(), command.distanceKm());

        // Paso 0: lectura consistente de Idempotency-Key antes de llamar a zones.
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }

        // Paso 1: cargar el viaje y comprobar autorización y estado.
        Ride current = switch (reader.findById(command.rideId())) {
            case Lookup.Found<Ride>(var found) -> found;
            case Lookup.NotFound<Ride> ignored -> null;
        };
        if (current == null) {
            return new Outcome.NotFound(command.rideId());
        }
        if (!canFinish(human, current)) {
            return new Outcome.Forbidden();
        }
        if (current instanceof Ride.Finished) {
            return new Outcome.InvalidStateTransition("FINISHED");
        }

        // Paso 2: validar destinationZoneId contra el servicio zones.
        switch (zones.checkZone(command.destinationZoneId())) {
            case ZonesCatalog.ZoneLookupResult.Exists ignored -> {
            }
            case ZonesCatalog.ZoneLookupResult.NotFound ignored -> {
                return new Outcome.InvalidDestinationZone(command.destinationZoneId());
            }
            case ZonesCatalog.ZoneLookupResult.Unavailable ignored -> {
                return new Outcome.DependencyUnavailable("zones");
            }
        }

        // Paso 3: aplicar transición de estado con Clock + RidePricingStrategy y persistir con bloqueo optimista.
        Instant now = clock.instant();
        RidePricingStrategy pricing = pricingRegistry.forType(current.vehicleType());
        TransitionResult<Ride.Transitioned<Ride.Finished>, Ride.Action> transition =
                current.finish(command.destinationZoneId(), command.distanceKm(), now, pricing);

        return switch (transition) {
            case TransitionResult.Rejected<Ride.Transitioned<Ride.Finished>, Ride.Action> ignored ->
                    new Outcome.InvalidStateTransition("FINISHED");
            case TransitionResult.Transitioned<Ride.Transitioned<Ride.Finished>, Ride.Action>(
                    Ride.Transitioned<Ride.Finished> transitioned) -> {
                List<EventDispatcher.OutgoingEvent> outgoing =
                        wrapEvents(transitioned.events(), command.correlationId());
                IdempotencyStore.IdempotencyRecord idempotencyRecord =
                        new IdempotencyStore.IdempotencyRecord(OPERATION, fingerprint, current.rideId());

                RideWriter.FinishOutcome writeOutcome = writer.finish(
                        transitioned.ride(),
                        current.version(),
                        command.idempotencyKey(),
                        idempotencyRecord,
                        outgoing,
                        now);

                yield switch (writeOutcome) {
                    case RideWriter.FinishOutcome.Finished ignored -> {
                        events.dispatch(outgoing);
                        yield new Outcome.Finished(transitioned.ride());
                    }
                    case RideWriter.FinishOutcome.IdempotencyKeyConflict ignored ->
                            resolveIdempotencyAfterConflict(command.idempotencyKey(), fingerprint);
                    case RideWriter.FinishOutcome.VersionConflict ignored ->
                            resolveStateAfterConflict(command, fingerprint);
                    case RideWriter.FinishOutcome.ConcurrentConflict ignored ->
                            resolveStateAfterConflict(command, fingerprint);
                };
            }
        };
    }

    private static boolean canFinish(Caller.Human caller, Ride ride) {
        return caller.hasRole(Role.ADMIN) || caller.userId().equals(ride.userId());
    }

    /** Relee clave y viaje para explicar el conflicto: la misma petición ya aplicada o el viaje ya cerrado por otra. */
    private Outcome resolveStateAfterConflict(Command command, String fingerprint) {
        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }
        if (reader.findById(command.rideId()) instanceof Lookup.Found<Ride>(Ride.Finished ignored)) {
            return new Outcome.InvalidStateTransition("FINISHED");
        }
        return new Outcome.ConcurrentConflict();
    }

    private Outcome resolveIdempotencyAfterConflict(UUID idempotencyKey, String fingerprint) {
        if (idempotencyStore.find(idempotencyKey)
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(var existing)) {
            return resolveIdempotency(existing, fingerprint);
        }
        return new Outcome.ConcurrentConflict();
    }

    private Outcome resolveIdempotency(
            IdempotencyStore.IdempotencyRecord existing, String expectedFingerprint) {
        if (!OPERATION.equals(existing.operation()) || !expectedFingerprint.equals(existing.fingerprint())) {
            return new Outcome.IdempotencyKeyReused();
        }
        return switch (reader.findById(existing.resourceId())) {
            case Lookup.Found<Ride>(Ride.Finished finished) -> new Outcome.AlreadyFinished(finished);
            case Lookup.Found<Ride> ignored -> new Outcome.ConcurrentConflict();
            case Lookup.NotFound<Ride> ignored -> new Outcome.ConcurrentConflict();
        };
    }

    private List<EventDispatcher.OutgoingEvent> wrapEvents(
            List<DomainEvent> domainEvents, UUID correlationId) {
        return domainEvents.stream()
                .map(event -> new EventDispatcher.OutgoingEvent(uuidGenerator.get(), correlationId, event))
                .toList();
    }

    private static String fingerprint(
            Caller.Human caller, RideId rideId, ZoneId destinationZoneId, Optional<DistanceKm> distanceKm) {
        String distance = distanceKm
                .map(d -> d.value().stripTrailingZeros().toPlainString())
                .orElse("");
        return caller.userId().value() + "|" + rideId.value() + "|" + destinationZoneId.value() + "|" + distance;
    }
}
