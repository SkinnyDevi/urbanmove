package com.urbanmove.reservations.architecture.ports.in.reservation;

import com.urbanmove.reservations.architecture.model.access.Caller;
import com.urbanmove.reservations.architecture.model.reservation.PageRequest;
import com.urbanmove.reservations.architecture.model.reservation.ReservationFilter;
import com.urbanmove.reservations.architecture.model.reservation.lifecycle.Reservation;
import java.util.List;
import java.util.Optional;

/** Puerto de entrada: listar reservas con filtros, paginación y proyección perezosa de expiración. */
public interface ListReservations {

    Result execute(Command command);

    /** Orden de listado de reservas con filtros opcionales y cursor opaco. */
    record Command(Caller caller, ReservationFilter filter, PageRequest page) {}

    /** Página de reservas ordenada de más reciente a más antigua. */
    record Page(List<Reservation> items, Optional<String> nextCursor) {

        public Page {
            items = List.copyOf(items);
        }
    }

    /** Resultado sellado del listado de reservas. */
    sealed interface Result {

        record Listed(Page page) implements Result {}

        record Forbidden() implements Result {}

        record InvalidCursor() implements Result {}
    }
}
