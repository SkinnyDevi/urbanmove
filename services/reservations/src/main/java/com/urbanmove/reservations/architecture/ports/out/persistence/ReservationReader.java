package com.urbanmove.reservations.architecture.ports.out.persistence;

import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.ReservationId;
import com.urbanmove.reservations.architecture.model.reservation.RideId;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleHold;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import com.urbanmove.reservations.architecture.ports.out.Lookup;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Puerto de salida de lectura de reservas, candados, marcadores de viaje y candidatos vencidos. */
public interface ReservationReader {

    Lookup<Reservation> findById(ReservationId reservationId);

    VehicleHold findVehicleHold(VehicleId vehicleId);

    Lookup<UserHold> findUserHold(UserId userId);

    Lookup<ActiveRideMarker> findActiveRide(VehicleId vehicleId);

    Lookup<EndedRideTombstone> findEndedRide(RideId rideId);

    ListOutcome list(SearchQuery query);

    ExpirationCandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken);

    /** Candado de unicidad activo del usuario (`USER#<userId>#HOLD`). */
    record UserHold(UserId userId, ReservationId reservationId, VehicleId vehicleId, Instant expiresAt) {
    }

    /** Marcador de viaje en curso sobre un vehículo (`VEHICLE#<vehicleId>#RIDE`). */
    record ActiveRideMarker(
            VehicleId vehicleId,
            RideId rideId,
            UserId userId,
            Instant startedAt,
            Instant expiresAt) {
    }

    /** Lápida de viaje ya finalizado (`RIDE_ENDED#<rideId>`). */
    record EndedRideTombstone(RideId rideId, VehicleId vehicleId, Instant finishedAt) {
    }

    /** Filtro de estado admitido por el lector en consultas de listado. */
    enum StateFilter {
        ACTIVE,
        CANCELLED,
        EXPIRED,
        CONVERTED
    }

    /** Consulta paginada de reservas con proyección perezosa en lectura respecto a `now`. */
    record SearchQuery(
            Set<StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> zoneId,
            int limit,
            Optional<String> cursor,
            Instant now) {

        public SearchQuery {
            statuses = Set.copyOf(statuses);
        }
    }

    /** Página de reservas proyectadas en lectura con su cursor opaco siguiente. */
    record ReservationPage(List<Reservation> items, Optional<String> nextCursor) {

        public ReservationPage {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado de una consulta de listado paginado. */
    sealed interface ListOutcome permits ListOutcome.Listed, ListOutcome.InvalidCursor {

        record Listed(ReservationPage page) implements ListOutcome {
        }

        record InvalidCursor() implements ListOutcome {
        }
    }

    /** Página de candidatos `ACTIVE` vencidos leídos de `gsi1` para el barrido de expiración. */
    record ExpirationCandidatePage(List<Reservation.Active> candidates, Optional<String> nextToken) {

        public ExpirationCandidatePage {
            candidates = List.copyOf(candidates);
        }
    }
}
