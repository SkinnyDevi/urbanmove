package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.Reservation;
import com.urbanmove.reservations.architecture.model.reservation.UserId;
import com.urbanmove.reservations.architecture.model.reservation.ZoneId;
import com.urbanmove.reservations.architecture.model.vehicle.VehicleId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Puerto de entrada: listar reservas con filtros, paginación y proyección perezosa de expiración. */
public interface ListReservations {

    Result execute(Command command);

    /** Filtro de estado admitido en el listado de reservas. */
    enum StateFilter {
        ACTIVE,
        CANCELLED,
        EXPIRED,
        CONVERTED
    }

    /** Orden de listado de reservas con filtros opcionales y cursor opaco. */
    record Command(
            Caller caller,
            Set<StateFilter> statuses,
            Optional<UserId> userId,
            Optional<VehicleId> vehicleId,
            Optional<ZoneId> zoneId,
            int limit,
            Optional<String> cursor) {

        public Command {
            statuses = Set.copyOf(statuses);
        }
    }

    /** Página de reservas ordenada de más reciente a más antigua. */
    record Page(List<Reservation> items, Optional<String> nextCursor) {

        public Page {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado del listado de reservas. */
    sealed interface Result permits Result.Listed, Result.Forbidden, Result.InvalidCursor {

        record Listed(Page page) implements Result {
        }

        record Forbidden() implements Result {
        }

        record InvalidCursor() implements Result {
        }
    }
}
