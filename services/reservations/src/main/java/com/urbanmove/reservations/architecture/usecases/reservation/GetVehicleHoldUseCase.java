package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.vehicle.hold.ActiveHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.EmptyHold;
import com.urbanmove.reservations.architecture.model.vehicle.hold.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: consulta consistente del apartado activo de un vehículo con expiración perezosa y privacidad. */
public final class GetVehicleHoldUseCase implements GetVehicleHold {

    private final ReservationReader reader;
    private final Clock clock;

    public GetVehicleHoldUseCase(ReservationReader reader, Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        if (!(command.caller() instanceof Caller.Human human)) {
            return new Result.Forbidden();
        }
        VehicleHold hold = reader.findVehicleHold(command.vehicleId()).projectIfExpired(clock.instant());
        return new Result.Found(viewFor(human, hold));
    }

    /** El identificador de la reserva solo lo ven su dueño y el personal. */
    private static HoldView viewFor(Caller.Human human, VehicleHold hold) {
        return switch (hold) {
            case EmptyHold(var vehicleId) ->
                    new HoldView(vehicleId, false, false, Optional.empty(), Optional.empty());
            case ActiveHold(var vehicleId, var reservationId, var ownerId, var expiresAt) -> {
                boolean heldByRequester = human.userId().equals(ownerId);
                boolean canSeeReservation =
                        heldByRequester || human.hasRole(Role.MAINTENANCE) || human.hasRole(Role.ADMIN);
                yield new HoldView(
                        vehicleId,
                        true,
                        heldByRequester,
                        Optional.of(reservationId).filter(_ -> canSeeReservation),
                        Optional.of(expiresAt));
            }
        };
    }
}
