package com.urbanmove.rides.architecture.usecases.ride.start;

import com.urbanmove.rides.architecture.model.ride.ReservationId;
import com.urbanmove.rides.architecture.model.ride.RideId;
import com.urbanmove.rides.architecture.model.ride.UserId;
import com.urbanmove.rides.architecture.model.ride.lifecycle.ActiveRide;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideChange;
import com.urbanmove.rides.architecture.model.ride.lifecycle.RideDetails;
import com.urbanmove.rides.architecture.ports.in.ride.StartRide;
import com.urbanmove.rides.architecture.ports.out.availability.AvailabilityCatalog;
import com.urbanmove.rides.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.rides.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.rides.architecture.ports.out.persistence.RideReader;
import com.urbanmove.rides.architecture.ports.out.persistence.RideWriter;
import com.urbanmove.rides.architecture.ports.out.reservations.ReservationsCatalog;
import com.urbanmove.rides.architecture.usecases.IdempotentRequest;
import com.urbanmove.rides.architecture.usecases.OutgoingEvents;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso `POST /rides`: comprueba idempotencia, valida reserva/apartado y disponibilidad y persiste atómicamente. */
public final class StartRideUseCase implements StartRide {

    public static final String OPERATION = "START_RIDE";

    private final ReservationCheck reservationCheck;
    private final VehicleCheck vehicleCheck;
    private final RideStartRecorder recorder;
    private final Clock clock;
    private final Supplier<UUID> uuidGenerator;

    public StartRideUseCase(
            IdempotencyStore idempotencyStore,
            RideReader reader,
            RideWriter writer,
            ReservationsCatalog reservations,
            AvailabilityCatalog availability,
            EventDispatcher events,
            Clock clock,
            Supplier<UUID> uuidGenerator) {
        this.recorder = new RideStartRecorder(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"),
                Objects.requireNonNull(reader, "reader"),
                Objects.requireNonNull(writer, "writer"),
                Objects.requireNonNull(events, "events"));
        this.reservationCheck = new ReservationCheck(Objects.requireNonNull(reservations, "reservations"));
        this.vehicleCheck = new VehicleCheck(Objects.requireNonNull(availability, "availability"));
        this.clock = Objects.requireNonNull(clock, "clock");
        this.uuidGenerator = Objects.requireNonNull(uuidGenerator, "uuidGenerator");
    }

    @Override
    public Outcome execute(Command command) {
        IdempotentRequest request = requestOf(command);
        // La clave se lee antes de llamar a ninguna dependencia.
        return recorder.replayOf(request).orElseGet(() -> startNew(command, request));
    }

    private Outcome startNew(Command command, IdempotentRequest request) {
        UserId userId = command.caller().userId();
        return switch (reservationCheck.check(userId, command.vehicleId(), command.reservationId())) {
            case ReservationCheck.Refused(var outcome) -> outcome;
            case ReservationCheck.Passed(var reservationId) -> startOnVehicle(command, reservationId, request);
        };
    }

    private Outcome startOnVehicle(
            Command command, Optional<ReservationId> reservationId, IdempotentRequest request) {
        return switch (vehicleCheck.check(command.vehicleId(), reservationId.isPresent())) {
            case VehicleCheck.Refused(var outcome) -> outcome;
            case VehicleCheck.Passed vehicle -> create(command, reservationId, vehicle, request);
        };
    }

    private Outcome create(
            Command command, Optional<ReservationId> reservationId, VehicleCheck.Passed vehicle, IdempotentRequest request) {
        RideDetails details = detailsOf(command, reservationId, vehicle);
        RideChange<ActiveRide> change = ActiveRide.start(details);
        var outgoing = OutgoingEvents.wrap(change.events(), command.correlationId(), uuidGenerator);
        return recorder.record(change.ride(), request, outgoing, details.startedAt());
    }

    private RideDetails detailsOf(Command command, Optional<ReservationId> reservationId, VehicleCheck.Passed vehicle) {
        return new RideDetails(
                new RideId("ride-" + uuidGenerator.get()),
                command.vehicleId(),
                vehicle.vehicleType(),
                command.caller().userId(),
                reservationId,
                vehicle.zoneId(),
                clock.instant());
    }

    private static IdempotentRequest requestOf(Command command) {
        return IdempotentRequest.of(
                command.idempotencyKey(),
                OPERATION,
                command.caller().userId().value(),
                command.vehicleId().value(),
                command.reservationId().map(ReservationId::value).orElse(""));
    }
}
