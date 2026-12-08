package com.urbanmove.reservations.architecture.usecases.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.access.Role;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.ports.in.reservation.GetVehicleHold;
import com.urbanmove.reservations.architecture.ports.out.persistence.ReservationReader;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

/** Caso de uso: consulta consistente del apartado activo de un vehículo con expiración perezosa y privacidad. */
public final class GetVehicleHoldUseCase implements GetVehicleHold {

    private final ReservationReader reservationReader;
    private final Clock clock;

    public GetVehicleHoldUseCase(ReservationReader reservationReader, Clock clock) {
        this.reservationReader = Objects.requireNonNull(reservationReader, "reservationReader");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        Caller caller = command.caller();
        if (!caller.hasRole(Role.USER)
                && !caller.hasRole(Role.MAINTENANCE)
                && !caller.hasRole(Role.ADMIN)) {
            return new Result.Forbidden();
        }

        VehicleHold projected = reservationReader
                .findVehicleHold(command.vehicleId())
                .projectIfExpired(clock.instant());

        return switch (projected) {
            case VehicleHold.Empty(var vehicleId) ->
                    new Result.Found(new HoldView(vehicleId, false, false, Optional.empty(), Optional.empty()));
            case VehicleHold.Active(var vehicleId, var reservationId, var ownerId, var expiresAt) -> {
                boolean heldByRequester =
                        caller instanceof Caller.Human human && human.userId().equals(ownerId);
                boolean canSeeReservationId = heldByRequester
                        || caller.hasRole(Role.MAINTENANCE)
                        || caller.hasRole(Role.ADMIN);
                Optional<ReservationId> visibleReservationId =
                        canSeeReservationId ? Optional.of(reservationId) : Optional.empty();
                yield new Result.Found(new HoldView(
                        vehicleId, true, heldByRequester, visibleReservationId, Optional.of(expiresAt)));
            }
        };
    }
}
